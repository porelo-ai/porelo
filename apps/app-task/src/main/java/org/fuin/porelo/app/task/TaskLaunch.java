package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.IntUnaryOperator;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.agents.AgentStaging;
import org.fuin.porelo.app.base.AgentBinary;
import org.fuin.porelo.app.base.CliErrors;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.GitCredentialNames;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.Offer;
import org.fuin.porelo.app.base.OpenSshFloor;
import org.fuin.porelo.app.base.OwnRepository;
import org.fuin.porelo.app.base.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.ProjectRegistry;
import org.fuin.porelo.app.base.SelectedProvider;
import org.fuin.porelo.app.base.StartSpec;
import org.fuin.porelo.app.base.TaskCertificates;
import org.fuin.porelo.app.base.TaskDone;
import org.fuin.porelo.app.base.TaskGiven;
import org.fuin.porelo.app.base.TaskGuide;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskLifecycle;
import org.fuin.porelo.app.base.TaskRepositories;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.base.TaskResult;
import org.fuin.porelo.app.base.TaskRunner;
import org.fuin.porelo.app.base.TaskWiring;
import org.fuin.porelo.app.egress.EgressReport;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MailboxGuide;
import org.fuin.porelo.app.messaging.MessageWatch;
import org.fuin.porelo.app.messaging.ReadingTasks;
import org.fuin.porelo.app.messaging.TaskCertificateRecords;
import org.fuin.porelo.app.messaging.TaskConversations;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.EcosystemDetector;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GrantRecord;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.HostForgeAddress;
import org.fuin.porelo.app.model.HostKeys;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.OrganizationProjects;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartRules;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.app.vault.HostFollow;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Starting a task: from reading the project file to a container that is up, wired and firewalled.
 *
 * <p>Lifted out of {@code TaskRunCommand} after the six wirings, so that starting a task is
 * something the domain does rather than something a CLI class does. The CLI and the interface have
 * to reach identical behavior through the same calls, and this was the last operation where they
 * did not: the daemon had to spawn the CLI and read a line of its output, because running the
 * command was the only way to start a task.
 *
 * <p><strong>The caller is handed the running task inside this class's own resource scope.</strong>
 * The installed agents are processes this opens and closes, and the paths that follow a start -
 * running the agent to completion, attaching a terminal - use them. Returning before closing them
 * would leak a process per task; closing them first would break the attach.
 *
 * <p>Public, unlike the wirings beside it, because the daemon calls it: that is the whole point of
 * lifting it out of the command.
 */
public final class TaskLaunch {

    private static final String MIRROR_IMAGE_AGE_DETAIL =
            "repository image read from the mirror as of its last fetch";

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
     * @param repository Which of the project's repositories the task works on. Never guessed: a
     *     request that names none is refused, because a command whose meaning depends on how many
     *     repositories exist today is one nobody can read.
     * @param parameters The values a start hands in, each with where it came from, not yet checked
     *     against the project's declarations.
     * @param branch Value of {@code --branch}: the task's branch at the forge named outright, or
     *     {@code null} for the one the project's scheme makes.
     * @param base The caller's starting branch, or null for the project and mirror default.
     * @param subagents Value of {@code --subagents}: the most subagents the agent may run at the
     *     same time, or {@code null} for what the project file says, and none when it says nothing.
     * @param parent The task whose MCP endpoint asked for this start, by container name, or {@code
     *     null} for a person's start. The daemon takes it from the socket the start came over.
     * @param shortName Optional container spelling, fixed when the task is created.
     * @param named The task name as the caller gave it, or {@code null} when the start took it from
     *     the repository or numbered it; recorded so a client shows the name a person chose.
     * @param allRepositories Whether the task reads every repository of its project, read only and
     *     with no gate, instead of working on one; refused beside an option that names one.
     * @param result The name of the one file the task hands back at its end, or {@code null} for
     *     none; fixed when the task is made.
     * @param readOnly Whether the task reads its one repository, read only and with no gate,
     *     instead of working on it; refused beside an option it cannot go with.
     * @param given The files the task is given to read, file name to text, empty for none; fixed
     *     when the task is made.
     * @param effort Value of {@code --effort}: one of the reasoning efforts the agent's definition
     *     lists, or {@code null} to pass none and leave it to the agent; fixed when the task is
     *     made.
     * @param stopOnExit Whether a normal session end stops and keeps the task.
     * @param endWithAgent Whether the agent ending ends the session too; implies stopOnExit.
     */
    public record Request(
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
            boolean endWithAgent) {

        /** Keeps the files in the order they were given, and unchangeable. */
        public Request {
            stopOnExit = stopOnExit || endWithAgent;
            given = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(given));
        }

        /**
         * Returns whether the task only reads: its one repository, or every repository of its
         * project. It has no gate and pushes nothing either way.
         *
         * @return {@code true} for {@code readOnly} or {@code allRepositories}.
         */
        public boolean reads() {
            return readOnly || allRepositories;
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
            return TaskLaunch.readOnlyRefusal(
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
         * Says why this request cannot end its session as it asks, or {@code null}: a task removed
         * when its session ends cannot also be stopped and kept then, and only a task with an agent
         * session has an agent whose end could end it.
         *
         * @return The refusal, a usage error; {@code null} when it keeps the task or chose neither.
         */
        public @Nullable String sessionEndRefusal() {
            if (endWithAgent && mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
                return "--end-with-agent ends the session when the agent ends, and needs an agent"
                        + " session (--attach agent, mode AGENT); a shell or a prompt run has none;"
                        + " start it without --end-with-agent";
            }
            if (keep || !stopOnExit) {
                return null;
            }
            return "--rm removes the task when its session ends, and "
                    + (endWithAgent ? "--end-with-agent" : "--stop-on-exit")
                    + " stops and keeps it then; give one of them";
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
         * <p>Each option refused names one repository or what its gate does with it, and a task
         * that reads them all has neither: taking one silently would start a task other than the
         * one asked for.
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
        public Request withTask(String name) {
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
         * Returns a builder holding every component of this one, the required ones counted as
         * given.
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
            builder.supplied.addAll(Builder.REQUIRED);
            return builder;
        }

        /**
         * Builds a {@link Request}: the one way one is made apart from its canonical constructor. A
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
            private int minutes = DEFAULT_MINUTES;
            private @Nullable String repository;
            private java.util.Map<String, String> credentials = java.util.Map.of();
            private java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given>
                    parameters = java.util.Map.of();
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
             * Sets {@code minutes}. Defaults to {@code DEFAULT_MINUTES}.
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
             *     request that names none is refused, because a command whose meaning depends on
             *     how many repositories exist today is one nobody can read.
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
             * @param value The values a start hands in, each with where it came from, not yet
             *     checked against the project's declarations.
             * @return This builder.
             */
            public Builder parameters(
                    final java.util.Map<String, org.fuin.porelo.core.project.Parameters.Given>
                            value) {
                this.parameters = java.util.Objects.requireNonNull(value, "parameters");
                supplied.add("parameters");
                return this;
            }

            /**
             * Sets {@code branch}. Defaults to {@code null}.
             *
             * @param value Value of {@code --branch}: the task's branch at the forge named
             *     outright, or {@code null} for the one the project's scheme makes.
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
             * @param value Value of {@code --subagents}: the most subagents the agent may run at
             *     the same time, or {@code null} for what the project file says, and none when it
             *     says nothing.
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
             * @param value The caller's starting branch, or null for the project and mirror
             *     default.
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
             *     {@code null} for a person's start. The daemon takes it from the socket the start
             *     came over.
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
             * @param value The task name as the caller gave it, or {@code null} when the start took
             *     it from the repository or numbered it; recorded so a client shows the name a
             *     person chose.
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
             * @param value Whether the task reads every repository of its project, read only and
             *     with no gate, instead of working on one; refused beside an option that names one.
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
             * @param value Whether the message filter screens each given file before anything is
             *     made.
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
             * @param value The name of the one file the task hands back at its end, or {@code null}
             *     for none; fixed when the task is made.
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
             *     definition lists, or {@code null} to pass none and leave it to the agent; fixed
             *     when the task is made.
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
             * Builds the TaskLaunch.Request.
             *
             * @return The TaskLaunch.Request.
             * @throws IllegalStateException When a required component was not given.
             */
            public Request build() {
                final java.util.List<String> missing =
                        REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
                if (!missing.isEmpty()) {
                    throw new IllegalStateException(
                            "TaskLaunch.Request is missing: " + String.join(", ", missing));
                }
                return new Request(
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
                        endWithAgent);
            }
        }
    }

    /**
     * A task that is up, and what a caller needs to do anything with it.
     *
     * @param runner Runs commands in it.
     * @param agents The installed agents, open only for the duration of the call.
     * @param selected The agent this task runs, or {@code null}.
     * @param container Container name.
     * @param environment What the container was given.
     * @param project The project it belongs to.
     * @param cleanUp Turns an exit code into the final one, removing the container unless the run
     *     asked to keep it. Handed over rather than duplicated: whether a container survives is one
     *     decision, and the attaching path needs it too.
     * @param model The model its agent runs on as the start settled it, or {@code null} for the
     *     agent's own default; an attended start hands it to the agent as the unattended run does.
     * @param effort The reasoning effort its agent is started with, or {@code null} for none; an
     *     attended start hands it to the agent as the unattended run does.
     */
    public record Running(
            TaskRunner runner,
            InstalledAgents agents,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            Project project,
            IntUnaryOperator cleanUp,
            @Nullable String model,
            @Nullable String effort) {

        /**
         * Creates a running task whose agent is started with no reasoning effort.
         *
         * @param runner Runs commands in it.
         * @param agents The installed agents.
         * @param selected The agent, or {@code null}.
         * @param container Container name.
         * @param environment What the container was given.
         * @param project The project.
         * @param cleanUp Turns an exit code into the final one.
         * @param model The model its agent runs on, or {@code null}.
         */
        public Running(
                TaskRunner runner,
                InstalledAgents agents,
                @Nullable InstalledAgent selected,
                String container,
                java.util.Map<String, String> environment,
                Project project,
                IntUnaryOperator cleanUp,
                @Nullable String model) {
            this(runner, agents, selected, container, environment, project, cleanUp, model, null);
        }

        /**
         * Creates a running task whose agent runs on its own default model.
         *
         * @param runner Runs commands in it.
         * @param agents The installed agents.
         * @param selected The agent, or {@code null}.
         * @param container Container name.
         * @param environment What the container was given.
         * @param project The project.
         * @param cleanUp Turns an exit code into the final one.
         */
        public Running(
                TaskRunner runner,
                InstalledAgents agents,
                @Nullable InstalledAgent selected,
                String container,
                java.util.Map<String, String> environment,
                Project project,
                IntUnaryOperator cleanUp) {
            this(runner, agents, selected, container, environment, project, cleanUp, null);
        }

        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "Running[" + container + "]";
        }
    }

    /** How long an unattended agent may run when nothing says otherwise. */
    public static final int DEFAULT_MINUTES = 30;

    /** What a task that reads every repository of its project is named when nobody names it. */
    public static final String ALL_REPOSITORIES_TASK = "all";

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

    /**
     * What {@link #runAgent} answers when there is no agent to run.
     *
     * <p>Distinct from the agent's own failure on purpose: "nothing was installed to do this" and
     * "the agent tried and failed" need different things from whoever reads it, and a caller that
     * collapsed them would send somebody looking through an empty log for a run that never started.
     */
    public static final int NO_AGENT = 69;

    /**
     * What {@link #runAgentInExisting} answers when the task's recorded effort is one its agent no
     * longer takes: nothing ran, and the way on is a new task.
     */
    public static final int EFFORT_GONE = 64;

    /** Exit code of a run whose time limit passed, or whose podman exec failed. */
    static final int TIMED_OUT = 124;

    /** What happens once a task is up. */
    @FunctionalInterface
    public interface AfterStart {

        /**
         * Takes over a running task.
         *
         * @param running The task, valid only for the duration of this call.
         * @return The exit code the run ends with.
         * @throws Exception If taking over fails; the launch reports it and cleans up.
         */
        int started(Running running) throws Exception;
    }

    private final PoreloContext context;

    private final StartSteps steps;

    private final HostPerson host;

    private final OrganizationProjects projects;

    /** Where the installed agents come from; the context's own, but for a test. */
    private final java.util.function.Supplier<InstalledAgents> installedAgents;

    private final @Nullable Path starterAgent;

    /** What this launch learns, settles and makes; its own, never shared. */
    private final LaunchState launchState;

    /**
     * Settles the model with the provider and refuses one the start cannot take: a model that is no
     * word, a provider the files name that this machine does not know, a model the agent has no
     * flag for, and, for a start through a task's MCP endpoint, one the project file's list does
     * not allow for the agent, whichever file named it.
     *
     * @return Whether the start is refused, which is said.
     */
    private boolean refusesModel(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        return modelRefusal(agent, project, projectFile, notices) != null;
    }

    /**
     * Settles the model as {@link #refusesModel} does, saying what it says as notices.
     *
     * @return Why the start is refused, which is said, or {@code null} when the model is settled.
     */
    private @Nullable StartRefusal modelRefusal(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        final String refused = modelRefused(agent, project, projectFile, notices);
        return refused == null ? null : refuse(notices, StartRefusal.AGENT_REFUSED, true, refused);
    }

    /**
     * Settles the model as {@link #modelRefusal} does, saying its progress but not its refusal.
     *
     * @return Why the start is refused, or {@code null} when the model is settled.
     */
    private @Nullable String modelRefused(
            final @Nullable InstalledAgent agent,
            final Project project,
            final java.nio.file.Path projectFile,
            final StartNotices notices) {
        String refused = ModelChoice.refusal(launchState.request.model(), "the model asked for");
        if (refused == null) {
            refused = ModelChoice.unknownProvider(project, context.providers().keySet());
        }
        if (refused == null && agent == null && launchState.request.model() != null) {
            // Recorded on a task no agent runs in, it would be shown as a model nothing uses.
            refused =
                    "no agent runs in this task, so the model "
                            + launchState.request.model()
                            + " would change nothing; start it without --model";
        }
        SelectedProvider serving = null;
        if (refused == null && agent != null) {
            try {
                serving = credentials().provider(agent);
            } catch (org.fuin.porelo.agent.api.AgentException ex) {
                refused = CliErrors.reason(ex);
            }
        }
        if (refused == null) {
            launchState.model =
                    ModelChoice.settle(
                            launchState.request.model(),
                            project,
                            serving == null ? null : serving.name());
            launchState.runModel = launchState.model.model();
        }
        if (refused == null
                && launchState.model.model() != null
                && agent != null
                && agent.definition().headless().modelFlag() == null) {
            refused =
                    agent.name()
                            + " does not take a model, so "
                            + launchState.model.model()
                            + (org.fuin.porelo.core.project.ModelDefault.START.equals(
                                            launchState.model.from())
                                    ? " would change nothing; start it without --model"
                                    : " named by the "
                                            + launchState.model.from()
                                            + " file for "
                                            + (serving == null ? "its provider" : serving.name())
                                            + " would change nothing; start another agent, or"
                                            + " remove it from the file");
        }
        if (refused == null && launchState.request.parent() != null && agent != null) {
            // A file that allows no endpoint has no list to hold a start to; one that cannot be
            // read allows nothing.
            java.util.@Nullable Optional<org.fuin.porelo.core.project.McpEndpoint> endpoint;
            try {
                endpoint = ProjectReader.endpoint(projectFile);
            } catch (ProjectException ex) {
                endpoint = null;
            }
            if (endpoint == null
                    || endpoint.isPresent()
                            && !endpoint.get().allows(agent.name(), launchState.model.model())) {
                refused =
                        "the project file's mcp.agents does not allow "
                                + agent.name()
                                + (launchState.model.model() == null
                                        ? " on its own default model"
                                        : " with model " + launchState.model.model());
            }
        }
        if (refused != null) {
            return refused;
        }
        if (launchState.model.model() != null) {
            say(
                    notices,
                    "model          "
                            + launchState.model.model()
                            + (launchState.model.label().isEmpty()
                                    ? ""
                                    : " (" + launchState.model.label() + ")")
                            + "  (from "
                            + launchState.model.from()
                            + ")");
        }
        return null;
    }

    /** Says a line of progress and shows it. */
    private static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }

    /** Says lines that warn, each as it is, and shows them. */
    static void warn(final StartNotices notices, final String... lines) {
        for (final String line : lines) {
            notices.notice(Notice.warning(line));
        }
        notices.flush();
    }

    /**
     * Says a refusal as {@link #refuse(StartNotices, StartRefusal, boolean, String...)} does, after
     * what the reporter's writers hold of a line.
     */
    private static StartRefusal refuse(
            final LaunchReporter reporter,
            final StartRefusal reason,
            final boolean nothingCreated,
            final String... detail) {
        reporter.flushSaid();
        return refuse(reporter.notices(), reason, nothingCreated, detail);
    }

    /** Notices without the progress a start says: only its warnings and refusals go on. */
    private record WarningsOnly(StartNotices notices) implements StartNotices {

        /** {@inheritDoc} */
        @Override
        public void notice(final Notice notice) {
            if (notice.stream() == Notice.Stream.ERR) {
                notices.notice(notice);
            }
        }

        /** {@inheritDoc} */
        @Override
        public void ended(final StartResult result) {
            notices.ended(result);
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }
    }

    /**
     * Says a refusal: its lines are written by {@link StartLines}, once, here.
     *
     * @param notices Where they go.
     * @param reason Why.
     * @param nothingCreated Whether a person is told that nothing of the task was made.
     * @param detail The lines about it, without Porelo's prefix.
     * @return {@code reason}.
     */
    private static StartRefusal refuse(
            final StartNotices notices,
            final StartRefusal reason,
            final boolean nothingCreated,
            final String... detail) {
        warn(
                notices,
                StartLines.lines(
                                new StartResult.Refused(
                                        reason, java.util.List.of(detail), nothingCreated))
                        .toArray(String[]::new));
        return reason;
    }

    /**
     * Constructor.
     *
     * @param context Where podman, the paths and the vault come from.
     * @param request What to start.
     */
    public TaskLaunch(PoreloContext context, Request request) {
        this(context, request, new StartSteps(step -> {}));
    }

    /**
     * Creates a launch with progress.
     *
     * @param context The machine.
     * @param request What to start.
     * @param steps Where progress goes.
     */
    public TaskLaunch(PoreloContext context, Request request, StartSteps steps) {
        this(context, request, steps, new HostPerson(context), agentSocket());
    }

    /** Creates a launch with the host's helper and the starter's SSH agent. */
    TaskLaunch(
            PoreloContext context,
            Request request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent) {
        this(context, request, steps, host, starterAgent, OrganizationProjects.of(context));
    }

    /** Creates a launch with the host's project files and helpers. */
    TaskLaunch(
            PoreloContext context,
            Request request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent,
            OrganizationProjects projects) {
        this(context, request, steps, host, starterAgent, projects, context::agents);
    }

    /** Creates a launch with the host's project files and helpers, and the agents it opens. */
    TaskLaunch(
            PoreloContext context,
            Request request,
            StartSteps steps,
            HostPerson host,
            @Nullable Path starterAgent,
            OrganizationProjects projects,
            java.util.function.Supplier<InstalledAgents> agents) {
        this.context = context;
        this.installedAgents = agents;
        this.launchState = new LaunchState(request);
        this.steps = steps;
        this.host = host;
        this.projects = projects;
        this.starterAgent = starterAgent;
    }

    /**
     * Asks the ecosystem adapters through another.
     *
     * @param asking Who asks an installed adapter.
     * @return This launch.
     */
    public TaskLaunch configuringWith(final EcosystemDetector asking) {
        launchState.adapters = asking;
        return this;
    }

    /** Says when a stopped task's recorded repository settings differ from the file now. */
    private void settingsMovedOn(
            final java.nio.file.Path projectFile,
            final String project,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices) {
        final org.fuin.porelo.wire.TaskProfile earlier =
                keptProfile(startContainer(ProjectReader.read(projectFile)));
        if (earlier == null || earlier.settingsHash() == null || earlier.settingsHash().isEmpty()) {
            return;
        }
        final RepositoryOwnSettings.Found now =
                DefaultProject.is(project)
                        ? RepositoryOwnSettings.of(context, projectFile, repository)
                        : RepositoryOwnSettings.ofOrganization(
                                context, projectFile, project, repository);
        final String hash = now == null ? "" : now.hash();
        if (!hash.equals(earlier.settingsHash())) {
            say(
                    notices,
                    "settings       "
                            + ImageChoice.FILE
                            + " of "
                            + repository.name()
                            + " changed since this task was created; this task keeps the egress and the other"
                            + " settings it held before, and a new task takes the new ones");
        }
    }

    /** Says each setting a repository's own file gives, with the file that gave it. */
    private static void said(final RepositoryOwnSettings.Found own, final StartNotices notices) {
        for (final var each : own.asked()) {
            notices.notice(
                    Notice.said(
                            "setting        "
                                    + RepositorySettingsText.line(each)
                                    + (each.removed()
                                            ? ""
                                            : "  (from "
                                                    + own.sources().getOrDefault(each.key(), "?")
                                                    + ")")));
        }
        notices.flush();
    }

    /**
     * Returns the project with a repository's own files in 'default' added, each setting they ask
     * for shown with its source; asked once when this machine has not allowed it.
     *
     * @return The project to start under, or {@code null} when what is asked was not allowed, which
     *     is said.
     * @throws ProjectException If a file cannot be read, says what only the project may, or makes
     *     no valid project.
     */
    private @org.jspecify.annotations.Nullable Project withOwnSettings(
            final Project project,
            final java.nio.file.Path projectFile,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices) {
        final RepositoryOwnSettings.Found own =
                repositorySettings(project, projectFile, repository);
        if (!DefaultProject.is(project.name())) {
            launchState.ownSettingsHash = own == null ? "" : own.hash();
            if (own == null) {
                return project;
            }
            said(own, notices);
            return own.project();
        }
        launchState.ownSettingsHash = own == null ? "" : own.hash();
        if (own == null) {
            return project;
        }
        said(own, notices);
        final java.util.List<org.fuin.porelo.core.project.file.RepositorySettings.Asked> toAllow =
                own.toAllow(context, repository.name());
        if (toAllow.isEmpty()) {
            return own.project();
        }
        if (launchState.request.dryRun()) {
            notices.notice(
                    Notice.said(
                            "settings       "
                                    + toAllow.size()
                                    + " not allowed on this machine yet; a start asks first"));
            return own.project();
        }
        final String refused = RepositorySettingsText.notAllowed(repository.name(), toAllow);
        // What was said comes before the question about it.
        notices.flush();
        if (launchState.offer == Offer.NOBODY
                || !launchState.offer.confirm(
                        "the porelo.yml of "
                                + repository.name()
                                + " asks for what this machine has not allowed: "
                                + String.join(
                                        "; ",
                                        toAllow.stream()
                                                .map(RepositorySettingsText::line)
                                                .toList()),
                        "Allow it for " + repository.name() + " on this machine?",
                        "",
                        true)) {
            steps.reasoned(java.util.List.of(refused));
            warn(notices, StartLines.PREFIX + refused);
            return null;
        }
        new RepositoryAllowance(context).allow(repository.name(), own.asked());
        notices.notice(
                Notice.said(
                        "settings       allowed for " + repository.name() + " on this machine"));
        return own.project();
    }

    /**
     * Previews the image, asking once for the lines a repository's unsigned {@code porelo.yml} adds
     * that this machine has not allowed for the project, as its own settings in 'default' are
     * asked.
     *
     * @return The preview, or {@code null} when what is asked was not allowed, which is said.
     * @throws ProjectException If a source is refused, or the file changed again before the yes.
     */
    private ImageChoice.@org.jspecify.annotations.Nullable Preview allowedPreview(
            final Project asDeclared,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices) {
        final ImageChoice.NotAllowed asked;
        try {
            return ImageChoice.preview(context, asDeclared, repository);
        } catch (ImageChoice.NotAllowed ex) {
            asked = ex;
        }
        if (launchState.request.dryRun() && DefaultProject.is(asDeclared.name())) {
            // The checkout's settings were said with the rest, the image among them.
            return asked.preview();
        }
        for (final var each : asked.toAllow()) {
            notices.notice(Notice.said("setting        " + RepositorySettingsText.line(each)));
        }
        if (launchState.request.dryRun()) {
            say(
                    notices,
                    "settings       "
                            + asked.toAllow().size()
                            + " image settings not allowed on this machine yet; a start asks first");
            return asked.preview();
        }
        if (!allowedImage(asked, asDeclared, repository, notices)) {
            return null;
        }
        say(
                notices,
                "settings       image allowed for "
                        + repository.name()
                        + " of "
                        + asDeclared.name()
                        + " on this machine");
        return ImageChoice.preview(context, asDeclared, repository);
    }

    /**
     * Asks once for the image lines a repository's unsigned file adds that this machine has not
     * allowed, before the fetch or after it, when the fetch brought the file first.
     *
     * @return Whether a person allowed them; a refusal is said.
     */
    private boolean allowedImage(
            final ImageChoice.NotAllowed asked,
            final Project asDeclared,
            final org.fuin.porelo.core.project.Repository repository,
            final StartNotices notices) {
        // What was said comes before the question about it.
        notices.flush();
        if (launchState.offer == Offer.NOBODY
                || !launchState.offer.confirm(
                        "the "
                                + asked.origin()
                                + " adds to the image what this machine has not allowed: "
                                + String.join(
                                        "; ",
                                        asked.toAllow().stream()
                                                .map(RepositorySettingsText::line)
                                                .toList()),
                        "Allow them for "
                                + repository.name()
                                + " of "
                                + asDeclared.name()
                                + " on this machine?",
                        "",
                        true)) {
            steps.reasoned(java.util.List.of(String.valueOf(asked.getMessage())));
            warn(notices, StartLines.PREFIX + asked.getMessage());
            return false;
        }
        asked.allow(context);
        return true;
    }

    /** A start uses the same settings snapshot to check credentials and to admit its files. */
    private RepositoryOwnSettings.@Nullable Found repositorySettings(
            Project project, Path file, org.fuin.porelo.core.project.Repository repository) {
        if (!launchState.repositorySettingsRead) {
            launchState.repositorySettings =
                    DefaultProject.is(project.name())
                            ? RepositoryOwnSettings.of(context, file, repository)
                            : RepositoryOwnSettings.ofOrganization(
                                    context, file, project.name(), repository);
            launchState.repositorySettingsRead = true;
        }
        return launchState.repositorySettings;
    }

    private Project credentialProject(
            Project project, Path file, org.fuin.porelo.core.project.Repository repository) {
        final RepositoryOwnSettings.Found own = repositorySettings(project, file, repository);
        return own == null ? project : own.project();
    }

    /**
     * Checks the credentials of a new start, saying what refuses it as notices.
     *
     * @return Why the start is refused, which is said, or {@code null} when its credentials are
     *     ready; the exit code the daemon answers is {@link #credentialCheckCode()}.
     */
    private @Nullable StartRefusal credentialRefusal(
            Project project,
            Path file,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        launchState.credentialCheckCode = 69;
        launchState.credentialRefusal = null;
        final StartRefusal refusal = credentialRefusalSteps(project, file, repository, reporter);
        if (refusal != null) {
            launchState.credentialCheckCode = refusal.exitCode();
        }
        return refusal;
    }

    /** Why a refused credential refuses, from what the check recorded of it. */
    private StartRefusal credentialReason() {
        final CredentialRefusal refusal = launchState.credentialRefusal;
        if (refusal == null) {
            return StartRefusal.CREDENTIAL_REFUSED;
        }
        return refusal.locked() ? StartRefusal.VAULT_LOCKED : StartRefusal.SIGN_IN_NEEDED;
    }

    private @Nullable StartRefusal credentialRefusalSteps(
            Project project,
            Path file,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        final Project effective = credentialProject(project, file, repository);
        if (!newArgumentsReady(effective, repository, reporter)) {
            return StartRefusal.WRONG_USE;
        }
        final boolean descriptionNeededForUsage =
                launchState.subagents != 0
                        || launchState.request.model() != null
                        || launchState.request.effort() != null
                        || !effective.providers().isEmpty()
                        || launchState.request.parent() != null;
        // With no description-dependent usage to refuse, a missing other credential needs no
        // adapter.
        if (!descriptionNeededForUsage && !otherCredentialsReady(effective, reporter)) {
            return credentialReason();
        }
        try (InstalledAgents agents = installedAgents.get()) {
            final InstalledAgent agent = select(agents);
            reportAgentChoice(reporter.notices());
            if (agent != null && refusesSubagents(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            if (refusesEffort(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            if (refusesOpening(agent, reporter.notices())) {
                return StartRefusal.WRONG_USE;
            }
            // What the model says as progress is said where the launch settles it, not here.
            reporter.flushSaid();
            if (modelRefusal(agent, effective, file, new WarningsOnly(reporter.notices()))
                    != null) {
                return StartRefusal.AGENT_REFUSED;
            }
            if (descriptionNeededForUsage && !otherCredentialsReady(effective, reporter)) {
                return credentialReason();
            }
            if (refusesCredential(agent, reporter.notices())) {
                return StartRefusal.CREDENTIAL_REFUSED;
            }
            return refusesStartCredentials(agent, effective, launchState.request.mode(), reporter)
                    ? credentialReason()
                    : null;
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return refuse(
                    reporter,
                    StartRefusal.CREDENTIAL_REFUSED,
                    false,
                    String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            // The records the model's credential is found in: cannot say, nothing was made.
            return refuse(
                    reporter,
                    StartRefusal.CREDENTIAL_REFUSED,
                    true,
                    effective.toolRepositories().isEmpty()
                            ? "the records of this machine's credentials cannot be read, so"
                                    + " the model's credential cannot be found: "
                                    + ex.getMessage()
                            : "the credentials this machine records cannot be read, so the"
                                    + " project's tool repositories cannot be matched to one: "
                                    + ex.getMessage());
        }
    }

    private boolean otherCredentialsReady(Project project, LaunchReporter reporter) {
        context.openIfShut(
                !project.credentials().isEmpty() || !launchState.request.credentials().isEmpty(),
                true,
                reporter.err());
        return !refusesOtherCredentials(project, launchState.request.mode(), reporter.notices());
    }

    /** Invalid usage must not be hidden by a missing or incompatible credential. */
    private boolean newArgumentsReady(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            LaunchReporter reporter) {
        try {
            launchState.values = project.parameters().resolve(launchState.request.parameters());
            launchState.trailers = filledTrailers(project, repository);
        } catch (ProjectException ex) {
            refuse(reporter, StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage()));
            return false;
        }
        if (!settleSubagents(project, new WarningsOnly(reporter.notices()))) {
            return false;
        }
        final boolean ungated = launchState.request.noGate() || launchState.request.reads();
        final String refused =
                ungated
                        ? StartCheck.hostServicesWithoutAGate(project)
                        : settleForgeBranch(project, repository);
        if (refused == null) {
            return true;
        }
        refuse(
                reporter,
                StartRefusal.WRONG_USE,
                true,
                (launchState.request.allRepositories()
                                ? "--all-repositories: "
                                : launchState.request.readOnly()
                                        ? "--read-only: "
                                        : launchState.request.noGate() ? "--no-gate: " : "")
                        + refused
                        + (launchState.request.allRepositories()
                                ? "; a task that reads them all has none"
                                : launchState.request.readOnly()
                                        ? "; a task that reads its repository has none"
                                        : launchState.request.noGate()
                                                ? "; start it with its gate"
                                                : ""));
        return false;
    }

    /** Takes the container a task name gives for the task it is of, saying so as a notice. */
    private void adopt(Project project, StartNotices notices) {
        // Only a name that reads as a container name can be another task's: a plain task name is
        // taken as given, and a dry run asks podman nothing for it.
        if (!org.fuin.porelo.runtime.ContainerName.isPorelo(launchState.request.task())) {
            return;
        }
        final TaskIdentities.Result identity =
                new TaskIdentities(context).lookup(launchState.request.task(), project.name());
        final String task =
                identity instanceof TaskIdentities.Found found
                        ? found.identity().task()
                        : launchState.request.task();
        if (!task.equals(launchState.request.task())) {
            say(
                    notices,
                    "task      '"
                            + launchState.request.task()
                            + "' is the container of task '"
                            + task
                            + "'; starting that");
            launchState.request = launchState.request.withTask(task);
        }
    }

    /**
     * A task that was already there, and what bringing it back came to.
     *
     * @param container Container name.
     * @param project Name of the project it belongs to.
     * @param code Exit code: 0 when it is up again, a refusal otherwise.
     * @param action What Start did or refused with, in the contract's words - {@code RESUME},
     *     {@code RERUN}, {@code RUNNING}, {@code NEEDS_VAULT} or {@code PREDATES_RESTART} - or
     *     {@code null} for a refusal that has no word there.
     * @param reason Why bringing it back was refused, or {@code null} when it was not refused; its
     *     exit code is {@code code}, and a caller needs no text to know why.
     */
    public record Existing(
            String container,
            String project,
            int code,
            @Nullable String action,
            @Nullable StartRefusal reason) {

        /**
         * Constructor for a task brought back, or answered with a word of the contract.
         *
         * @param container Container name.
         * @param project Project name.
         * @param code Exit code.
         * @param action What Start did, or {@code null}.
         */
        public Existing(String container, String project, int code, @Nullable String action) {
            this(container, project, code, action, null);
        }

        /**
         * Keeps the answer whole.
         *
         * @param container Container name.
         * @param project Project name.
         * @param code Exit code.
         * @param action What Start did, or {@code null}.
         * @param reason Why it was refused, or {@code null}.
         * @throws IllegalArgumentException If the reason's exit code is not {@code code}.
         */
        public Existing {
            if (reason != null && code != reason.exitCode()) {
                throw new IllegalArgumentException(
                        "an answer's code is its reason's exit code: "
                                + reason
                                + " answers "
                                + reason.exitCode()
                                + ", not "
                                + code);
            }
        }

        /**
         * A refusal with its reason, answering the reason's exit code.
         *
         * @param container Container name.
         * @param project Project name.
         * @param reason Why.
         * @param action What the contract calls it, or {@code null}.
         * @return The answer.
         */
        static Existing refused(
                String container, String project, StartRefusal reason, @Nullable String action) {
            return new Existing(container, project, reason.exitCode(), action, reason);
        }
    }

    /**
     * What Start did with a task whose container was up and whose agent's run had ended: its run
     * goes on in that container.
     */
    public static final String RERUN = "RERUN";

    /**
     * Says whether the agent of a task whose container is up has ended its run, by the reading the
     * task list takes for {@code ENDED}, and with nothing of it still live.
     *
     * <p>That reading alone let a second agent start beside a live one: an end at the time limit is
     * recorded before the stop that may fail, a log can read as ended while its waiter still waits,
     * and a person's agent in the task's session writes no log at all. So a run counts as ended
     * only when nothing waits on it and no agent runs in the container; what cannot be read counts
     * as running, and the start then refuses.
     */
    private boolean runEnded(final String container) {
        final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
        if (profile == null || profile.agent() == null) {
            return false;
        }
        final Path state = context.paths().tasks().containerState(container);
        if (AgentEnding.of(context).about(container, true, profile.agent(), state) == null) {
            return false;
        }
        return !RunLimit.mayBeWaitedOn(state, RunLimit.Waiter::alive)
                && !agentMayRunIn(container, profile.agent());
    }

    /**
     * Says whether the task's agent may run in its container: a process of its binary is there,
     * started by a run or by a person in the session alike, or the container's processes or the
     * agent's binary cannot be read.
     */
    boolean agentMayRunIn(final String container, final String agent) {
        final String binary = agentBinaryName(agent);
        if (binary == null) {
            return true;
        }
        final java.util.Optional<java.util.List<java.util.List<String>>> processes =
                context.podman().processes(container);
        return processes.isEmpty()
                || processes.get().stream().anyMatch(words -> runsBinary(words, binary));
    }

    /** Returns the bare name of an installed agent's binary, or {@code null} when none is read. */
    private @Nullable String agentBinaryName(final String agent) {
        try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
            return agents.find(agent).map(found -> found.definition().binary()).orElse(null);
        } catch (RuntimeException ex) {
            // An agent that cannot be asked has no binary to tell its process by.
            return null;
        }
    }

    /**
     * Says whether a process runs a binary: by any of its words, which may be the binary's path
     * after an interpreter and its options, a script named after it, or the title the program gave
     * itself. A tmux process is not the agent, though its command line may name the agent it
     * started.
     */
    private static boolean runsBinary(final java.util.List<String> words, final String binary) {
        if (words.isEmpty() || baseName(words.get(0)).equals("tmux")) {
            return false;
        }
        return words.stream()
                .map(TaskLaunch::baseName)
                .anyMatch(
                        name ->
                                name.equals(binary)
                                        || name.equals(binary + ".js")
                                        || name.equals(binary + ".mjs")
                                        || name.equals(binary + ".cjs"));
    }

    private static String baseName(final String word) {
        return word.substring(word.lastIndexOf('/') + 1);
    }

    /**
     * Brings an existing task back, or says it is running, and says what it does as notices.
     *
     * <p>A refusal is answered with its {@link StartRefusal} in {@link Existing#reason()}, and said
     * once, in the words of {@link StartLines}; a caller needs no text to know why. A question for
     * the person, where one is asked, stays with the command.
     *
     * @param notices Where progress, warnings and refusals go, as they happen.
     * @param goingIn Whether the caller goes into a running task itself, as a person's start at a
     *     terminal does: then a running task is answered with code 0 and {@code RUNNING}, and
     *     nothing is said of it here.
     * @return What happened, or {@code null} when there is nothing to bring back and the task has
     *     to be created.
     */
    public @Nullable Existing startExisting(final StartNotices notices, boolean goingIn) {
        launchState.credentialRefusal = null;
        if (launchState.certifiedAhead != null) {
            // The key names the task: one drawn is always a new task, never one brought back.
            return null;
        }
        final NoticeWriter out = NoticeWriter.of(notices, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        final LaunchReporter reporter = new LaunchReporter(notices, out, err);
        boolean heldForRun = false;
        try {
            final Existing found = startExistingSteps(reporter, goingIn);
            // A run to begin again keeps the task's reservation until it has begun, so a second
            // start in between is refused rather than finding the run ended too and running a
            // second agent beside it. Not for an opening text, which the daemon refuses unrun.
            heldForRun =
                    found != null
                            && found.code() == 0
                            && RERUN.equals(found.action())
                            && opening() == null;
            return found;
        } catch (TaskReservations.ContainerNameTaken ex) {
            launchState.nameTaken = ex;
            refuse(reporter, StartRefusal.NAME_TAKEN, false, String.valueOf(ex.getMessage()));
            return Existing.refused(ex.container, ex.project, StartRefusal.NAME_TAKEN, null);
        } catch (final TaskReservations.LeftoverNotDeleted ex) {
            refuse(reporter, StartRefusal.LEFTOVER_NOT_DELETED, false, ex.detail());
            return Existing.refused("", "", StartRefusal.LEFTOVER_NOT_DELETED, null);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            launchState.credentialRefusal = new CredentialRefusal("", true, null);
            refuse(
                    reporter,
                    launchState.reservationVaultRefusal,
                    true,
                    String.valueOf(ex.getMessage()));
            return Existing.refused("", "", launchState.reservationVaultRefusal, null);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } finally {
            if (!heldForRun) {
                releaseReservation();
            }
        }
    }

    /**
     * Says why an existing task cannot be brought back as this start asks, when it was made the
     * other kind: one that reads its whole project, or one with a gate on one repository.
     *
     * <p>Its kind was fixed when it was made, by what its container mounts: a gated task brought
     * back for reading would still hold its gate, its token and its certificate, and a reading task
     * brought back for one repository still has none of them. Read from the directory of what it
     * reads, which is there from before its container until its removal.
     *
     * @param container The existing task.
     * @return The refusal, a usage error, or {@code null} when the start asks for its own kind.
     */
    private @Nullable String otherKind(final String container) {
        final TaskRepositories made = new TaskRepositories(context.paths(), container);
        final boolean reads = made.exists();
        if (launchState.request.reads() && !reads) {
            final String option =
                    launchState.request.readOnly() ? "--read-only" : "--all-repositories";
            return container
                    + " was made to work on one repository and stays so; start a new task with "
                    + option
                    + " under another name to "
                    + (launchState.request.readOnly()
                            ? "read its repository"
                            : "read every repository");
        }
        if (made.single()) {
            // Made read only on its repository: named again, or by its name alone, it comes back.
            if (launchState.request.allRepositories() || launchState.request.noGate()) {
                return container
                        + " was made to read one repository and stays so; start it again without "
                        + (launchState.request.noGate() ? "--no-gate" : "--all-repositories")
                        + ", or start a new task under another name";
            }
            return null;
        }
        if (reads && launchState.request.readOnly()) {
            return container
                    + " was made to read every repository and stays so; start it again without"
                    + " --read-only, or start a new task under another name";
        }
        final boolean namesOne =
                launchState.request.repository() != null
                                && !launchState.request.repository().isBlank()
                        || launchState.request.noGate();
        if (reads && namesOne) {
            return container
                    + " was made to read every repository and stays so; start it again without "
                    + (launchState.request.noGate() ? "--no-gate" : "--repository")
                    + ", or start a new task under another name";
        }
        return null;
    }

    /**
     * Refuses bringing a task back: says why once, in the words of {@link StartLines}, and answers
     * with the reason, whose exit code the answer carries; {@code action} is the word the contract
     * calls the refusal by, or {@code null} for one it names none for.
     */
    private static Existing existingRefused(
            final LaunchReporter reporter,
            final String container,
            final String project,
            final StartRefusal reason,
            final @Nullable String action,
            final String... detail) {
        refuse(reporter, reason, false, detail);
        return Existing.refused(container, project, reason, action);
    }

    /** Why a resume that ended with an exit code other than 0 was refused. */
    static @Nullable StartRefusal resumeRefusal(final TaskControl.Outcome outcome) {
        return switch (outcome) {
            case NEEDS_VAULT -> StartRefusal.VAULT_LOCKED;
            case PREDATES_RESTART, TOKENS_NOT_KEPT -> StartRefusal.TASK_PREDATES_RESTART;
            case HELPERS_INCOMPLETE, NOT_TAKEN_BACK -> StartRefusal.HELPERS_NOT_UP;
            case NOT_A_TASK -> StartRefusal.WRONG_USE;
            case NO_CONTAINER -> StartRefusal.CONTAINER_GONE;
            default -> null;
        };
    }

    private @Nullable Existing startExistingSteps(
            final LaunchReporter reporter, final boolean goingIn) throws java.io.IOException {
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();

        if (launchState.request.dryRun()
                || launchState.request.allRepositoriesRefusal() != null
                || launchState.request.readOnlyRefusal() != null
                || launchState.request.resultRefusal() != null
                || launchState.request.givenRefusal() != null
                || launchState.request.sessionEndRefusal() != null) {
            // A dry run must touch nothing, and asking the runtime what exists is touching it. The
            // launch says what it would do; the listing's startAction says which case applies.
            // A start refused for what it asks is refused by the launch, before it touches
            // anything.
            return null;
        }
        final Project project;
        try {
            project = ProjectReader.read(launchState.request.projectFile());
        } catch (RuntimeException ex) {
            // Not this method's refusal to make: the launch reads the same file and says what is
            // wrong with it far better than a guess here would.
            return null;
        }

        adopt(project, reporter.notices());
        final String container = startContainer(project);
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> summary =
                context.podman().poreloTasks().stream()
                        .filter(found -> found.name().equals(container))
                        .findFirst();
        if (summary.isEmpty()) {
            if (new TaskIdentities(context)
                    .newTaskRefusal(project.name(), launchState.request.task())
                    .isEmpty())
                new TaskReservations(context)
                        .checkClaim(project.name(), launchState.request.task(), container);
            return null;
        }
        if (launchState.request.prompt() != null
                || opening() != null
                || !goingIn && continuesFromInbox(container)) {
            NoAgent.requireAgent(context, container);
        }
        if (launchState.request.shortName() != null) {
            final java.util.Optional<String> immutable =
                    TaskIdentities.shortNameRefusal(
                            new TaskIdentities(context).read(summary.get()),
                            launchState.request.shortName());
            if (immutable.isPresent()) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container + ": " + immutable.orElseThrow());
            }
        }
        reserveTask(project, container, err);
        // Refused by the launch: a stopped task needs 'ssh-keygen -Y' as a new one does. A running
        // one is only gone into, which needs no signature.
        if (!summary.get().running()
                && OpenSshFloor.ask(context.runner()) instanceof OpenSshFloor.TooOld) {
            return null;
        }
        final String theirs = ofAnotherProject(summary.get(), project.name());
        if (theirs != null) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_OF_ANOTHER_PROJECT,
                    null,
                    theirs);
        }
        launchState.startingBranch = TaskBase.recorded(context, container);
        // The parts it recorded stay, and a place given to a start that brings it back is its
        // run's, never dropped.
        final String moved = broughtBackAt(container);
        if (moved != null) {
            final PartsRefused refused = launchState.partsRefused;
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    refused != null && refused.rule() != null
                            ? StartRefusal.PARTS_BROKEN
                            : StartRefusal.RIGHTS_CHANGED,
                    null,
                    container + ": " + moved);
        }
        // Its branch at the forge was settled when it was created and recorded; one handed to a
        // start that brings it back would change nothing, and say nothing.
        if (launchState.request.branch() != null
                || (launchState.request.base() != null
                        && "FROM".equals(launchState.request.base().source()))) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with its branch, which stays as it was; start a new task"
                            + " for another branch");
        }
        // Fixed when it was created, as its agent was set up then, and handed to its agent again
        // from its record; a different number handed to a start that brings it back would change
        // nothing, and say nothing.
        final int kept = keptSubagents(container);
        if (launchState.request.subagents() != null && launchState.request.subagents() != kept) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with --subagents "
                            + kept
                            + ", which stays as it was; start it again without --subagents, or"
                            + " remove it and start a new task");
        }
        // A task's values were fixed when it was created, in its environment and its record; a
        // value handed to a start that brings it back would change neither, and said nothing.
        if (!launchState.request.parameters().isEmpty()) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with its values, which stay as they were; start it"
                            + " again without --set, --set-file and --set-env, or remove it and start"
                            + " a new task");
        }
        // Its files were written and mounted when it was made; a start that brings it back changes
        // none of them.
        if (!launchState.request.given().isEmpty()) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " was started with the files it was given, which stay as they were;"
                            + " start it again without --given, or remove it and start a new task");
        }
        // Its box was mounted when it was made, under the name it was made with.
        if (launchState.request.result() != null) {
            final String keptResult = new TaskResult(context.paths()).name(container);
            if (!launchState.request.result().equals(keptResult)) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + (keptResult == null
                                        ? " was started without --result"
                                        : " was started with --result " + keptResult)
                                + ", which stays as it was; start it again without --result, or"
                                + " remove it and start a new task");
            }
        }
        if (launchState.request.stopOnExit() || launchState.request.endWithAgent()) {
            final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
            if (profile == null
                    || (launchState.request.stopOnExit() && !profile.stopOnExit())
                    || (launchState.request.endWithAgent() && !profile.endWithAgent())) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " keeps the session end choices it was started with; start it"
                                + " again without --stop-on-exit and --end-with-agent, or give a"
                                + " new task name");
            }
        }
        if (launchState.request.model() != null) {
            final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
            if (profile != null && !launchState.request.model().equals(profile.model())) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " was started with "
                                + (profile.model() == null
                                        ? "the agent's default model"
                                        : "model '" + profile.model() + "'")
                                + "; start it again without --model, or give a new task name to use"
                                + " another model");
            }
        }
        // Handed to its agent again from its record, which its agent, updated since, may no longer
        // take: refused before the task is brought back, since it keeps its effort.
        final String gone = recordedEffortGone(container);
        if (gone != null) {
            return existingRefused(
                    reporter, container, project.name(), StartRefusal.EFFORT_GONE, null, gone);
        }
        // Handed to its agent again from its record, as its model is: another would change
        // nothing, and say nothing.
        if (launchState.request.effort() != null) {
            final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
            if (profile != null && !launchState.request.effort().equals(profile.effort())) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_KEPT_AS_MADE,
                        null,
                        container
                                + " was started with "
                                + (profile.effort() == null
                                        ? "no effort"
                                        : "effort '" + profile.effort() + "'")
                                + "; start it again without --effort, or give a new task name to"
                                + " use another effort");
            }
        }
        // A task's repository was fixed when it was created and cannot change, so a caller that
        // names a different one believes something false about work it is about to resume - and
        // would then look for that work where it is not. Ignoring it silently is the one answer
        // that leaves them believing it; the recorded one wins either way, so this says so rather
        // than acting on either.
        final String named;
        try {
            named =
                    launchState.request.repository() == null
                                    || launchState.request.repository().isBlank()
                            ? launchState.request.repository()
                            : GateSupport.repository(project, launchState.request.repository())
                                    .name();
        } catch (ProjectException ex) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.WRONG_USE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        final String recorded = summary.get().repository();
        if (named != null
                && !named.isBlank()
                && recorded != null
                && !recorded.isBlank()
                && !named.equals(recorded)) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    container
                            + " works on '"
                            + recorded
                            + "', not '"
                            + named
                            + "'. A task's repository is fixed when the task is created.");
        }
        final String otherKind = otherKind(container);
        if (otherKind != null) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_KEPT_AS_MADE,
                    null,
                    otherKind);
        }

        if (!(summary.get().running() && goingIn && launchState.request.prompt() == null)) {
            // Its last run's record, session and result, which this start replaces.
            final RunSettling.Before before;
            try {
                before =
                        RunSettling.of(context).keepBeforeStart(container, summary.get().running());
            } catch (java.io.IOException ex) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_NOT_KEPT,
                        null,
                        "what the last run of "
                                + container
                                + " left could not be kept, so it was not started: "
                                + ex.getMessage());
            }
            if (before == RunSettling.Before.TOO_SOON) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.LAST_RUN_JUST_ENDED,
                        null,
                        "the last run of "
                                + container
                                + " ended just now and how cannot be read yet; start it again in"
                                + " about ten seconds");
            }
        }

        if (summary.get().running()) {
            // Its live helpers need current stop hooks even when no new task is being started.
            if (!hooksReady(reporter.notices())) {
                return Existing.refused(
                        container, project.name(), StartRefusal.MACHINE_UNSUPPORTED, null);
            }
            // A person at a terminal who gave no prompt goes into it, whatever its agent does.
            if (goingIn && launchState.request.prompt() == null) {
                RunLimit.goneInto(context.paths().tasks().containerState(container));
                return new Existing(container, project.name(), 0, "RUNNING");
            }
            // Up is not running: an agent whose run ended in a container still up is started
            // again in it, as the task list says of it, and only a run still going is refused.
            // Without a prompt only an unattended task's is, from its inbox.
            final boolean ended = runEnded(container);
            if (ended && (launchState.request.prompt() != null || continuesFromInbox(container))) {
                // A run again in a container still up runs an agent with nobody attached too.
                final String heldRerun = held();
                if (heldRerun != null) {
                    return existingRefused(
                            reporter,
                            container,
                            project.name(),
                            StartRefusal.STARTS_HELD,
                            "RUNNING",
                            heldRerun);
                }
                return new Existing(container, project.name(), 0, RERUN);
            }
            if (goingIn) {
                return new Existing(container, project.name(), 0, "RUNNING");
            }
            if (ended) {
                return existingRefused(
                        reporter,
                        container,
                        project.name(),
                        StartRefusal.TASK_RUNNING,
                        "RUNNING",
                        container
                                + " is up and its agent's run has ended; start it again with"
                                + " --prompt to run it,\n"
                                + "       or go into it with 'porelo task attach "
                                + container
                                + "'.");
            }
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.TASK_RUNNING,
                    "RUNNING",
                    container
                            + " is already running\n"
                            + "       go into it with 'porelo task attach "
                            + container
                            + "'.");
        }

        // A stopped task brought back to run its agent with nobody attached, by a prompt or from
        // its inbox, waits while the account's starts are held; one a person goes into does not.
        final String heldBack =
                runsUnattended() || !goingIn && continuesFromInbox(container) ? held() : null;
        if (heldBack != null) {
            return existingRefused(
                    reporter, container, project.name(), StartRefusal.STARTS_HELD, null, heldBack);
        }
        // Where a stopped unattended task resumes its certificate is read first: one that ended
        // does not come back to run on its word.
        final @Nullable String certificateEnded =
                runsUnattended() || !goingIn && continuesFromInbox(container)
                        ? new TaskState(context).certificateEnd(container)
                        : null;
        if (certificateEnded != null) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.CERTIFICATION_REFUSED,
                    null,
                    "its certificate ended at " + certificateEnded);
        }
        final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
        final Path runtime = context.paths().tasks().containerState(container);
        if (!java.nio.file.Files.isDirectory(runtime) && new TaskState(context).saved(container)) {
            final TaskHelpers saved =
                    TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
            final boolean needsTokens =
                    saved.helpers().stream()
                            .anyMatch(
                                    helper ->
                                            "gate".equals(helper.name())
                                                    || "vault".equals(helper.name()));
            context.openIfShut(needsTokens, true, err);
            final java.util.Optional<TaskSecrets.Tokens> keptTokens =
                    needsTokens
                            ? new TaskSecrets(context).read(container)
                            : java.util.Optional.of(new TaskSecrets.Tokens(null, null));
            if (keptTokens.isPresent() && TaskControl.tokensLost(saved, keptTokens.get())) {
                // Before its credentials: no key stored now brings back the tokens it was never
                // kept with, so a refusal naming a credential sends a person the wrong way.
                final int code =
                        ResumeLines.render(
                                new TaskControl.Resumed(
                                        TaskControl.Outcome.TOKENS_NOT_KEPT,
                                        0,
                                        saved.helpers().size(),
                                        null,
                                        null,
                                        java.util.List.of()),
                                container,
                                out,
                                err,
                                null);
                return new Existing(
                        container,
                        project.name(),
                        code,
                        "PREDATES_RESTART",
                        StartRefusal.TASK_PREDATES_RESTART);
            }
            if (keptTokens.isEmpty()) {
                launchState.credentialRefusal =
                        new CredentialRefusal(
                                profile == null || profile.agent() == null ? "" : profile.agent(),
                                true,
                                null);
                final int code =
                        ResumeLines.render(
                                new TaskControl.Resumed(
                                        TaskControl.Outcome.NEEDS_VAULT,
                                        0,
                                        saved.helpers().size(),
                                        null,
                                        null,
                                        java.util.List.of()),
                                container,
                                out,
                                err,
                                null);
                return new Existing(
                        container, project.name(), code, "NEEDS_VAULT", StartRefusal.VAULT_LOCKED);
            }
        }
        // A repository its project no longer names takes its own settings with it; the task
        // still comes back, on its project's.
        org.fuin.porelo.core.project.@Nullable Repository worked = null;
        if (recorded != null && !recorded.isBlank()) {
            try {
                worked = GateSupport.repository(project, recorded);
            } catch (ProjectException ex) {
                worked = null;
            }
        }
        try {
            final Project effective =
                    worked == null
                            ? project
                            : credentialProject(project, launchState.request.projectFile(), worked);
            if (profile != null) {
                final org.fuin.porelo.wire.TaskMode mode =
                        refusesWithoutCredential(launchState.request.mode())
                                ? launchState.request.mode()
                                : profile.mode();
                if (refusesRecordedCredentials(profile, container, effective, mode, reporter)) {
                    return Existing.refused(container, project.name(), credentialReason(), null);
                }
            } else if (refusesOtherCredentials(
                    effective, launchState.request.mode(), reporter.notices())) {
                return Existing.refused(container, project.name(), credentialReason(), null);
            }
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.CREDENTIAL_REFUSED,
                    null,
                    String.valueOf(ex.getMessage()));
        } catch (ProjectException ex) {
            return existingRefused(
                    reporter,
                    container,
                    project.name(),
                    StartRefusal.WRONG_USE,
                    null,
                    String.valueOf(ex.getMessage()));
        }
        if (!hooksReady(reporter.notices())) {
            return Existing.refused(
                    container, project.name(), StartRefusal.MACHINE_UNSUPPORTED, null);
        }

        // Into the project's conversations again: a task that existed before its project named a
        // transport, or before a machine took part in it, was never enrolled, and starting it again
        // left it outside - its messages were queued to a transport that had no account for it.
        // Enrolling keeps what exists, so it is harmless each time; what it cannot do is said, and
        // the task comes back all the same, its workspace being in it.
        final Path state = context.paths().tasks().containerState(container);
        if (java.nio.file.Files.isDirectory(state)) {
            steps.recordIn(state);
        }
        // Its agent as its start recorded it, so the room shows it by the name it had.
        final org.fuin.porelo.wire.TaskProfile recordedProfile = keptProfile(container);
        if (recordedProfile != null
                && recordedProfile.settingsHash() != null
                && !recordedProfile.settingsHash().isEmpty()
                && recorded != null
                && !recorded.isBlank()) {
            try {
                settingsMovedOn(
                        launchState.request.projectFile(),
                        project.name(),
                        GateSupport.repository(project, recorded),
                        reporter.notices());
            } catch (ProjectException ex) {
                warn(
                        reporter.notices(),
                        StartLines.PREFIX
                                + "cannot compare the task's recorded repository settings: "
                                + ex.getMessage());
            }
        }
        final String outside =
                new TaskConversations(context)
                        .enroll(
                                project,
                                container,
                                recordedProfile == null ? null : recordedProfile.agent(),
                                steps);
        if (outside != null) {
            warn(
                    reporter.notices(),
                    StartLines.PREFIX + outside,
                    "       it starts again, outside the conversation; its messages wait until it is"
                            + " in");
        }
        // A task made before its box opened to its agent, or before agents were told about it, gets
        // both now; and its guide as this version writes it, where its container mounts one.
        try {
            informed(project, container, false);
        } catch (final java.io.IOException ex) {
            warn(
                    reporter.notices(),
                    StartLines.PREFIX
                            + "its mailbox or its guide could not be made ready: "
                            + ex.getMessage(),
                    "       it starts again; its agent may not reach its mailbox or know about it");
        }
        // A task brought back at a pull request or at another task's waiting push starts its next
        // run there before its agent runs, always as the task recorded it: a start that names no
        // part carries the default ones, which are not the task's.
        final RunPlace inState =
                RunPlace.readFrom(context.paths().tasks().containerState(container));
        final RunPlace resumedAt =
                inState != null
                        ? inState
                        : RunPlace.readFrom(context.paths().tasks().taskRecord(container));
        if (resumedAt != null && resumedAt.beginsRun()) {
            launchState.runStarts.begin(container, resumedAt);
        }
        // Its workspace, its branch and its uncommitted changes are all in that container. What has
        // to be started again is everything that lives on the host, which is what resume does.
        steps.at(container);
        steps.started(StartStep.Step.HELPERS);
        try {
            final TaskControl.Resumed resumed = new TaskControl(context).resume(container);
            final int code = ResumeLines.render(resumed, container, out, reporting(err), null);
            if (code == 0) {
                // Brought back, it works again: an end a stop wrote no longer holds, so a restart
                // of the host after this finds it interrupted, not stopped.
                new TaskRunRecords(context).runStarted(container);
            }
            // Only once it runs again: its container takes the move, and its gate serves the fetch.
            final String unmoved =
                    code == 0 && resumedAt != null && resumedAt.beginsRun()
                            ? atPinnedHead(
                                    context.tasks(), container, resumedAt, java.util.Map.of())
                            : null;
            if (unmoved != null) {
                refuse(reporter, StartRefusal.RUN_PLACE_NOT_REACHED, false, unmoved);
                steps.reasoned(java.util.List.of(unmoved));
                steps.finish(69);
                return Existing.refused(
                        container, project.name(), StartRefusal.RUN_PLACE_NOT_REACHED, null);
            }
            steps.finish(code);
            return new Existing(
                    container,
                    project.name(),
                    code,
                    switch (resumed.outcome()) {
                        case NEEDS_VAULT -> "NEEDS_VAULT";
                        case PREDATES_RESTART, TOKENS_NOT_KEPT -> "PREDATES_RESTART";
                        case ALREADY_RUNNING -> "RUNNING";
                        case RESUMED, NO_HELPERS_RECORDED, HELPERS_INCOMPLETE, NOT_TAKEN_BACK ->
                                "RESUME";
                        default -> null;
                    },
                    code == 0 ? null : resumeRefusal(resumed.outcome()));
        } catch (CommandException ex) {
            steps.dependencyFailed(ex.standardError());
            throw ex;
        } catch (RuntimeException ex) {
            steps.reasoned(
                    java.util.List.of(java.util.Objects.requireNonNullElse(ex.getMessage(), "")));
            steps.finish(70);
            throw ex;
        } finally {
            steps.clear();
        }
    }

    /**
     * Returns the number of subagents a task's start settled, as its record keeps it.
     *
     * @param container The task's container.
     * @return The number; 0 for a task whose record does not say, which is what it was told.
     */
    private int keptSubagents(String container) {
        final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
        return profile == null ? 0 : profile.subagents();
    }

    /** Returns what a task's start recorded, from where it runs or else from its durable record. */
    /**
     * Says why a task's recorded effort cannot be handed to its agent as installed now, if it
     * cannot.
     *
     * @param container The task's container.
     * @return The refusal, or {@code null} when it has none, the agent still takes it, or the agent
     *     is not installed (refused where that is).
     */
    private @Nullable String recordedEffortGone(String container) {
        final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
        if (profile == null || profile.effort() == null || profile.agent() == null) {
            return null;
        }
        try (InstalledAgents agents = installedAgents.get()) {
            final InstalledAgent agent = agents.find(profile.agent()).orElse(null);
            return agent == null
                    ? null
                    : TaskSession.effortGone(container, agent.definition(), profile.effort());
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            // An agent that cannot be asked is refused where it is started, in its own words.
            return null;
        }
    }

    private org.fuin.porelo.wire.@Nullable TaskProfile keptProfile(String container) {
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        // After a reboot, before the resume puts the runtime directory's records back.
        return profile != null
                ? profile
                : org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().taskRecord(container));
    }

    static @Nullable String ofAnotherProject(
            org.fuin.porelo.runtime.ContainerSummary found, String project) {
        return TaskInventory.ofAnotherProject(found, project);
    }

    /**
     * Says what a task in {@code default} may not be given, and narrows what it would be given by
     * default.
     *
     * <p>{@code default}'s settings are Porelo's and cannot be changed (decided on 2026-10-01): no
     * egress beyond what the agent needs, so no credential for another destination, no other
     * upstream, and no blocked connection let through by a prompt. Whoever needs any of that makes
     * a project repository and follows it.
     *
     * @return Why the start is refused, or {@code null} when it may go ahead.
     */
    private @org.jspecify.annotations.Nullable String defaultRefuses() {
        final String way =
                "; that is what a project repository is for: write its project.yml and follow it";
        if (!launchState.request.credentials().isEmpty()) {
            return "a task in '"
                    + DefaultProject.NAME
                    + "' holds no credential beyond its agent's own"
                    + way;
        }
        if (launchState.request.upstream() != null) {
            return "a task in '"
                    + DefaultProject.NAME
                    + "' sends its approved work to its repository's origin and"
                    + " nowhere else"
                    + way;
        }
        if ("prompt".equals(launchState.request.clearance())
                || "allow".equals(launchState.request.clearance())) {
            launchState.request = launchState.request.toBuilder().clearance("deny").build();
        }
        return null;
    }

    /**
     * What a start returns when the person took another way to start: {@link #retry()} says which.
     */
    static final int RETRY = -2;

    /**
     * Says, before the task line and in the reply, that an unnamed task took another name than its
     * repository's because something held that one.
     *
     * @param note The line, or {@code null} when the first name was free.
     * @return This launch.
     */
    public TaskLaunch nameHeld(final @Nullable String note) {
        launchState.nameNote = note;
        return this;
    }

    /**
     * Returns the line that says the task's name is not the first choice.
     *
     * @return The line, or {@code null}.
     */
    public @Nullable String nameNote() {
        return launchState.nameNote;
    }

    /**
     * Returns the way the person took instead of a refusal, for the caller to start again with.
     *
     * @return {@code "shell"}, {@code "name:<name>"}, or {@code null}.
     */
    @Nullable String retry() {
        return launchState.retry;
    }

    /**
     * Asks whether to start under the next free name, where earlier work of this name waits at the
     * gate.
     *
     * @param earlier The refusal.
     * @param free The next free name, or {@code null} when none was found.
     * @param offer Who is asked.
     * @return {@code "name:<free>"} on a yes, or {@code null}.
     */
    static @Nullable String nameInstead(
            final String earlier, final @Nullable String free, final Offer offer) {
        return free != null
                        && offer != Offer.NOBODY
                        && offer.confirm(earlier, "Start it as '" + free + "' instead?", "", false)
                ? "name:" + free
                : null;
    }

    /**
     * Asks whether to start a shell in the task instead of an agent that cannot work.
     *
     * @param missing What is missing.
     * @param offer Who is asked.
     * @return {@code "shell"} on a yes, or {@code null}.
     */
    static @Nullable String shellInstead(final String missing, final Offer offer) {
        return offer != Offer.NOBODY
                        && offer.confirm(missing, "Start a shell in the task instead?", "", false)
                ? "shell"
                : null;
    }

    /**
     * Offers what a refusal would name, through the given helper: at a terminal, a person is asked
     * and the remedy run.
     *
     * @param offer The helper.
     * @return This launch.
     */
    public TaskLaunch offering(final Offer offer) {
        launchState.offer = offer;
        return this;
    }

    /**
     * Lets a start on a host whose root switched on {@code start-uncertified} go on without a
     * certificate, after a warning and a yes. The host alone decides whether it may: no answer here
     * starts a task uncertified on a host that is not in test mode.
     *
     * @param yes Whether {@code --yes} answers the question.
     * @param asker Who is asked; {@link Offer.Asker#NOBODY} without a terminal or with {@code
     *     --no-input}, which refuses unless {@code yes}.
     * @return This launch.
     */
    public TaskLaunch startingUncertified(final boolean yes, final Offer.Asker asker) {
        launchState.uncertifiedYes = yes;
        launchState.uncertifiedAsker = asker;
        return this;
    }

    /**
     * Whether this start goes on without a certificate: the host holds {@code start-uncertified},
     * the warning was said, and the person or {@code --yes} said yes. Asked once per start.
     */
    /**
     * Whether this start goes on without a certificate, saying the warning as a notice; the
     * question after it is asked of the person by the command, as before.
     */
    private boolean startsUncertified(final StartNotices notices) {
        if (launchState.uncertified == null) {
            final Offer.Asker asker = launchState.uncertifiedAsker;
            boolean going = false;
            if (asker != null && host.switches().contains(HostPerson.START_UNCERTIFIED)) {
                warn(
                        notices,
                        StartLines.PREFIX
                                + "this host is in test mode, so the task starts WITHOUT a"
                                + " certificate: what it passes on is vouched for by nobody");
                if (launchState.uncertifiedYes) {
                    going = true;
                } else {
                    final String answer = asker.ask("Start the task without the check? y/N");
                    final String given =
                            answer == null ? "" : answer.strip().toLowerCase(java.util.Locale.ROOT);
                    going = given.equals("y") || given.equals("yes");
                }
            }
            launchState.uncertified = going;
        }
        return launchState.uncertified;
    }

    /** A task's name as a reader gives it: one ref component, no pattern. */
    private static final java.util.regex.Pattern READABLE =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    /**
     * Returns the first name a reader may not give, or {@code null} when every one is a task's.
     *
     * @param tasks The names.
     * @return The first that is no task's name, or {@code null}.
     */
    public static @Nullable String unreadable(final java.util.List<String> tasks) {
        for (final String task : tasks) {
            if (task == null || !READABLE.matcher(task).matches()) {
                return String.valueOf(task);
            }
        }
        return null;
    }

    /** The most characters a caller's key may have. */
    public static final int CALLER_KEY_MOST = 200;

    /**
     * Says why a caller's key cannot be kept, or {@code null} when it can.
     *
     * <p>The key is the caller's own and opaque to Porelo, so nothing else of it is judged: only
     * what a listing could not give back as it was given.
     *
     * @param key The key, as given.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String callerKeyRefusal(final String key) {
        if (key.codePointCount(0, key.length()) > CALLER_KEY_MOST) {
            return "is longer than " + CALLER_KEY_MOST + " characters";
        }
        if (key.codePoints().anyMatch(Character::isISOControl)) {
            return "holds a control character";
        }
        return null;
    }

    /**
     * Starts this task with a key of its caller's own, which List and Watch give back on its row
     * from then on: after a restart of the caller, of the daemon or of the machine, and after a
     * start that failed once its container was made. A label never changes it, and a resume keeps
     * it.
     *
     * @param key The key, or {@code null} or {@code ""} for none.
     * @return This launch.
     * @throws IllegalArgumentException When the key cannot be kept.
     */
    public TaskLaunch keyedBy(final @Nullable String key) {
        if (key == null || key.isEmpty()) {
            launchState.callerKey = null;
            return this;
        }
        final String refused = callerKeyRefusal(key);
        if (refused != null) {
            throw new IllegalArgumentException("the caller's key " + refused);
        }
        launchState.callerKey = key;
        return this;
    }

    /**
     * A start's purpose found no certified key left in the project's stock; the start waits for the
     * person to certify more.
     */
    public static final class NoCertifiedKey extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** The project whose stock is empty. */
        public final String project;

        /** The purpose the start asked for. */
        public final String purpose;

        /**
         * The refusal.
         *
         * @param project The project.
         * @param purpose The purpose.
         */
        public NoCertifiedKey(final String project, final String purpose) {
            super(
                    "project "
                            + project
                            + "'s stock holds no certified key for this purpose; certify more"
                            + " (porelo task certify --stock) and start again");
            this.project = project;
            this.purpose = purpose;
        }
    }

    /**
     * Says why a start cannot draw its key from a stock, or {@code null} when it can.
     *
     * @param purpose The purpose, as given.
     * @param callerKey The caller's key, or {@code null} or {@code ""} for none.
     * @param taskNamed Whether the start names its task.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String certifiedAheadRefusal(
            final String purpose, final @Nullable String callerKey, final boolean taskNamed) {
        final String refused = KeyStock.purposeRefusal(purpose);
        if (refused != null) {
            return "the purpose " + refused;
        }
        if (callerKey == null || callerKey.isEmpty()) {
            return "a start that draws its key from a stock needs a caller key";
        }
        if (taskNamed) {
            return "a start that draws its key from a stock takes no task name: the key names the"
                    + " task";
        }
        return null;
    }

    /**
     * Starts this task from the oldest certified key of a purpose in the project's stock: the key
     * names the task and leaves the stock, and the task starts certified, with no ssh agent asked,
     * attended or not, with a workspace or without one. It always creates a new task. The caller's
     * key is claimed before a key is drawn, and a start refused before its container is begun gives
     * its key back.
     *
     * @param purpose The purpose, or {@code null} or {@code ""} for none.
     * @return This launch.
     * @throws IllegalArgumentException When the purpose cannot name a stock, there is no caller key
     *     or the start names its task.
     */
    public TaskLaunch certifiedAhead(final @Nullable String purpose) {
        if (purpose == null || purpose.isEmpty()) {
            launchState.certifiedAhead = null;
            return this;
        }
        final String refused =
                certifiedAheadRefusal(
                        purpose, launchState.callerKey, launchState.request.named() != null);
        if (refused != null) {
            throw new IllegalArgumentException(refused);
        }
        launchState.certifiedAhead = purpose;
        return this;
    }

    /**
     * The refusal of a start whose stock had no certified key of its purpose left.
     *
     * @return The project and purpose, or {@code null} when the start was not refused for it.
     */
    public @Nullable NoCertifiedKey noCertifiedKey() {
        return launchState.noCertifiedKey;
    }

    /**
     * Why a start that brings a task back was refused for its parts.
     *
     * @param rule The rule of Porelo's own the recorded parts break with this start, or {@code
     *     null} when the start names other parts or another place than the task recorded, the
     *     contract's {@code RightsChanged}.
     */
    public record PartsRefused(org.fuin.porelo.gate.review.TaskParts.@Nullable Broken rule) {}

    /**
     * Returns why the start that brought a task back was refused for its parts, so a caller answers
     * it as the contract's error.
     *
     * @return The refusal, or {@code null} when it was not refused for them.
     */
    public @Nullable PartsRefused partsRefused() {
        return launchState.partsRefused;
    }

    /**
     * Starts a task's run at its place once the task is made or brought back and before its agent
     * runs: the review's, which this area does not know.
     */
    @FunctionalInterface
    public interface RunStarts {

        /** Starts nothing: a launch made without the review's parts. */
        RunStarts NONE = (container, place) -> {};

        /**
         * Starts the run; a place where no run begins ({@link RunPlace#beginsRun()}) starts
         * nothing.
         *
         * @param container The task's container.
         * @param place Its role and place.
         * @throws RuntimeException When the run cannot start, in the words the caller answers with;
         *     the start is refused then.
         */
        void begin(String container, RunPlace place);

        /** A run that could not begin, said in the start's words; the start is refused. */
        final class Refused extends RuntimeException {

            private static final long serialVersionUID = 1L;

            /**
             * Constructor.
             *
             * @param said Why, for a person.
             * @param cause What refused it, or null.
             */
            public Refused(final String said, final @Nullable Throwable cause) {
                super(said, cause);
            }
        }
    }

    /**
     * Says what starts a task's run at its place, for this launch.
     *
     * @param starts The review's run start.
     * @return This launch.
     */
    public TaskLaunch startingRuns(final RunStarts starts) {
        launchState.runStarts = java.util.Objects.requireNonNull(starts, "starts");
        return this;
    }

    /**
     * Says what is called once each time a run begins, so a caller that does not wait for the run's
     * end knows when the task works again.
     *
     * @param begins Called on the run's own thread, once its limit is recorded and its log is its
     *     own.
     * @return This launch.
     */
    public TaskLaunch whenRunBegins(final Runnable begins) {
        launchState.runBegins = java.util.Objects.requireNonNull(begins, "begins");
        return this;
    }

    /**
     * Has a run of a task from its inbox keep the limit its start recorded, when none was given
     * now.
     *
     * @return This launch.
     */
    public TaskLaunch keepingRecordedLimit() {
        launchState.recordedLimit = true;
        return this;
    }

    /**
     * Starts this task with the parts and at the place its start checked: a gated task that names
     * no place works at its own gate push, and the landed work of the tasks its parts name is shown
     * to it, read only, as {@code origin/landed/<task>/<branch>}. A task brought back keeps what it
     * recorded, held to the parts its start named.
     *
     * @param taken The checked parts and place.
     * @return This launch.
     * @throws IllegalArgumentException When a task it reads is named by no task's name.
     */
    public TaskLaunch at(final StartParts taken) {
        final String refused = unreadable(taken.parts().readLanded());
        if (refused != null) {
            throw new IllegalArgumentException("'" + refused + "' is no task's name");
        }
        launchState.startParts = taken;
        launchState.runPlace = taken.place();
        launchState.reads = taken.parts().readLanded();
        return this;
    }

    /**
     * Asks once, at a start in {@code default} on a repository a project of the organization names,
     * whether to take it out of {@code default}; the start goes on in {@code default} either way.
     * Without it the start only says so, as a start through the daemon does.
     *
     * @param offer Who is asked: a person at a terminal.
     * @return This launch.
     */
    public TaskLaunch askingToLeaveDefault(final Offer offer) {
        launchState.leavingDefault = offer;
        return this;
    }

    /**
     * Says, once and not as a failure, that a project of the organization names this repository of
     * {@code default} and how it is taken out, and asks a person who can answer.
     */
    private void sayNamedInDefault(final StartNotices notices, final String repository) {
        final DefaultNamed.@Nullable Named named = DefaultNamed.of(context, repository);
        if (named == null) {
            return;
        }
        say(notices, "named          " + named.said());
        if (!launchState.request.dryRun()
                && launchState.leavingDefault != Offer.NOBODY
                && launchState.leavingDefault.confirm(
                        "'" + named.project() + "' names '" + repository + "'",
                        "Take it out of '"
                                + DefaultProject.NAME
                                + "' once this start is through and no task of it works on"
                                + " it? This start goes on in '"
                                + DefaultProject.NAME
                                + "' either way",
                        "",
                        true)) {
            launchState.leaveDefault = repository;
        }
    }

    /**
     * Takes the repository out of {@code default} on the person's yes, once the start is through,
     * through the same removal an interface makes: a task of {@code default} still on it, this
     * start's own among them, keeps it there, and that is said with what to do.
     */
    private void leaveDefaultIfSaid(final PrintWriter out, final PrintWriter err) {
        final PrintedNotices printed = new PrintedNotices(out, err);
        leaveDefaultIfSaid(printed);
        printed.flush();
    }

    /** Takes the repository out of {@code default} as above, saying what came of it as notices. */
    private void leaveDefaultIfSaid(final StartNotices notices) {
        final String repository = launchState.leaveDefault;
        if (repository == null) {
            return;
        }
        launchState.leaveDefault = null;
        final DefaultNamed.Removal removal;
        try {
            removal = DefaultNamed.remove(context, new TaskInventory(context).tasks(), repository);
        } catch (java.io.UncheckedIOException ex) {
            // The repository is out of 'default'; only what its files were allowed is left behind.
            notices.notice(Notice.warning(String.valueOf(ex.getMessage())));
            return;
        }
        switch (removal) {
            case DefaultNamed.Removal.Removed removed -> {
                notices.notice(
                        Notice.said(
                                "removed        "
                                        + repository
                                        + " from '"
                                        + DefaultProject.NAME
                                        + "'; its mirror and anything waiting in it stay"));
                removed.keys()
                        .forEach(
                                key ->
                                        notices.notice(
                                                Notice.said(
                                                        "forgot         deploy key '"
                                                                + key.title()
                                                                + "' "
                                                                + key.fingerprint()
                                                                + " - remove it at the forge")));
                notices.flush();
            }
            case DefaultNamed.Removal.InUse used ->
                    warn(
                            notices,
                            StartLines.PREFIX
                                    + "'"
                                    + repository
                                    + "' stays in '"
                                    + DefaultProject.NAME
                                    + "' while "
                                    + String.join(", ", used.tasks())
                                    + " works on it; remove that task, then 'porelo project default"
                                    + " remove "
                                    + repository
                                    + "'");
            case DefaultNamed.Removal.NotThere missing ->
                    warn(
                            notices,
                            StartLines.PREFIX
                                    + "'"
                                    + DefaultProject.NAME
                                    + "' has no repository called '"
                                    + missing.repository()
                                    + "' any more");
        }
    }

    /**
     * Has the starting person's machine certify the task's key over this start's own input and
     * output, as a start through SSH from there does.
     *
     * @param in Where the certificate comes from.
     * @param out Where the request goes.
     * @return This launch.
     */
    public TaskLaunch certifyingOver(final java.io.BufferedReader in, final PrintWriter out) {
        launchState.certifyIn = in;
        launchState.certifyOut = out;
        return this;
    }

    /**
     * Has the person's computer certify the task's key through an interface, as the daemon's {@code
     * Start} does when it is asked to.
     *
     * @param waits Where the answer arrives.
     * @param asker How this start asks.
     * @return This launch.
     */
    public TaskLaunch certifyingBy(
            final CertificateWaits waits, final CertificateWaits.Asker asker) {
        launchState.certificateWaits = waits;
        launchState.certificateAsker = asker;
        return this;
    }

    private TaskCertification.@org.jspecify.annotations.Nullable Certifier remoteCertifier(
            final String project, final boolean onAHost, final java.util.List<String> certifiers) {
        if (launchState.certifyIn != null) {
            return new StdinCertifier(
                    launchState.certifyIn,
                    java.util.Objects.requireNonNull(launchState.certifyOut),
                    certifiers);
        }
        return launchState.certificateWaits == null
                        || !TaskCertifying.asksThePerson(project, onAHost)
                ? null
                : launchState.certificateWaits.certifier(
                        java.util.Objects.requireNonNull(launchState.certificateAsker), certifiers);
    }

    /**
     * Shows what a host this machine never met offers as notices, and records its key when a person
     * says it is the one its owner publishes; the question is asked of the person by the command,
     * as before.
     *
     * @param host The host.
     * @param notices Where what it offers and a refusal go.
     * @return Whether the host is known now.
     */
    boolean trustUnmet(final String host, final StartNotices notices) {
        if (launchState.offer == Offer.NOBODY) {
            return false;
        }
        final java.util.List<HostKeys.Offered> offered = HostKeys.offeredBy(context, host);
        if (offered.isEmpty()) {
            return false;
        }
        final HostKeys.Offered key =
                offered.stream()
                        .filter(one -> one.type().equals("ssh-ed25519"))
                        .findFirst()
                        .orElse(offered.get(0));
        warn(
                notices,
                java.util.stream.Stream.concat(
                                java.util.stream.Stream.of(StartLines.PREFIX + host + " offers:"),
                                offered.stream()
                                        .map(
                                                one ->
                                                        String.format(
                                                                "    %-20s %s",
                                                                one.type(), one.fingerprint())))
                        .toArray(String[]::new));
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        final boolean known =
                launchState.offer.resolve(
                        new Offer.Remedy(
                                "this machine has never met " + host,
                                "Trust its "
                                        + key.type()
                                        + " key "
                                        + key.fingerprint()
                                        + ", as its owner publishes it?",
                                "porelo credentials trust-host " + host,
                                "",
                                true,
                                () -> {
                                    try {
                                        return HostKeys.trust(context, host, key.fingerprint())
                                                != null;
                                    } catch (final java.io.IOException ex) {
                                        warn(
                                                notices,
                                                StartLines.PREFIX
                                                        + "the key could not be recorded: "
                                                        + ex.getMessage());
                                        return false;
                                    }
                                },
                                () -> HostKeys.known(context, host)),
                        err);
        return known;
    }

    /**
     * Returns why the upstream could not be read, when that is what refused this start.
     *
     * @return The answer, or {@code null} when the start was not refused for it.
     */
    public UpstreamProbe.@Nullable Answer unreadableUpstream() {
        return launchState.unreadableUpstream;
    }

    /**
     * Reads the upstream of the repository this start is for, as the gate will.
     *
     * @param project The project.
     * @return What is in the way, or {@code null} when nothing is.
     */
    UpstreamProbe.@Nullable Finding upstreamFinding(final Project project) {
        final String upstream = launchState.request.upstream();
        if (project.securityClass() == org.fuin.porelo.core.project.SecurityClass.OFFLINE
                && upstream != null) {
            // Refused as itself when the workspace is opened: an offline project takes no
            // --upstream.
            return null;
        }
        try {
            return UpstreamProbe.forStart(
                    context,
                    project,
                    GateSupport.repository(project, launchState.request.repository()),
                    upstream);
        } catch (final RuntimeException ex) {
            // A repository that is not there is refused as itself, by the check before this one.
            return null;
        }
    }

    /**
     * Offers to store a key for an upstream that refused this machine with nothing stored for it,
     * and reads it again.
     *
     * <p>Only where nothing is stored: with a key declared and refused, which key the forge expects
     * is the forge's to know, so nothing is offered that could only be a guess. Never taken by
     * {@code --yes}: there is no harmless default for a path.
     *
     * @param finding What the first read found.
     * @param project The project.
     * @param err Where it is asked and said.
     * @return What a second read found, or the first finding when nothing was stored.
     */
    public UpstreamProbe.@Nullable Finding storeRefusedKey(
            final UpstreamProbe.Finding finding, final Project project, final PrintWriter err) {
        final String url =
                launchState.request.upstream() != null && !launchState.request.upstream().isBlank()
                        ? launchState.request.upstream()
                        : GateSupport.repository(project, launchState.request.repository())
                                .upstream();
        if (launchState.offer == Offer.NOBODY
                || url == null
                || finding.answer().cause() != UpstreamProbe.Cause.KEY_REFUSED
                || GitCredentialNames.kindOf(url) != GitCredentialNames.Kind.KEY) {
            return finding;
        }
        final CredentialDeclarations.Check check = new NeedCredentials(context).checkGit(url);
        if (check.outcome() == CredentialDeclarations.Outcome.READY
                || check.outcome() == CredentialDeclarations.Outcome.VAULT_LOCKED
                || (check.credential() != null
                        && check.credential().source()
                                != org.fuin.porelo.core.credential.Credential.Source.VAULT)) {
            return finding;
        }
        final org.fuin.porelo.core.credential.Credential record = check.credential();
        if (record == null) {
            // Nothing is declared yet, so there is no id, instance or holder to run a declaration
            // with; the finding already tells what to type.
            return finding;
        }
        final String entry = record.id();
        final String path =
                launchState.offer.text(
                        finding.answer().detail(),
                        "Path of a private key to store as '"
                                + entry
                                + "' for it ('porelo credentials keys' lists this account's):",
                        CredentialDeclarations.storeCommandFor(record, "<the private key file>"));
        if (path == null) {
            return finding;
        }
        // The command's own code, on this terminal: it asks for the vault's passphrase where it has
        // to.
        final java.util.List<String> declare =
                new java.util.ArrayList<>(CredentialDeclarations.storeArgumentsFor(record, path));
        declare.set(0, PoreloBinary.path());
        context.exec().applyAsInt(declare);
        return upstreamFinding(project);
    }

    /**
     * Returns the text an attended task's agent takes as its session's first turn: the prompt of a
     * start whose mode is {@code AGENT}, which runs nothing at the start.
     *
     * @return The text, or {@code null} for any other start.
     */
    public @Nullable String opening() {
        return launchState.request.mode() == org.fuin.porelo.wire.TaskMode.AGENT
                ? launchState.request.prompt()
                : null;
    }

    /**
     * Says, for an attended start given a prompt, that its agent cannot take the prompt as its
     * session's first turn. A usage error, refused before any credential is asked for.
     *
     * @param agent The selected agent, or {@code null} for none.
     * @param err Where the refusal is said.
     * @return Whether the start is refused.
     */
    private boolean refusesOpening(
            final @Nullable InstalledAgent agent, final StartNotices notices) {
        final String opening = opening();
        if (opening == null || agent == null) {
            return false;
        }
        try {
            agent.definition().attendedCommand(null, opening);
            return false;
        } catch (final org.fuin.porelo.agent.api.AgentException ex) {
            warn(notices, StartLines.PREFIX + ex.getMessage());
            return true;
        }
    }

    /** The refusal shared by terminal, daemon and child starts. */
    public TaskReservations.@Nullable ContainerNameTaken containerNameTaken() {
        return launchState.nameTaken;
    }

    private String startContainer(Project project) {
        final TaskIdentities.Result result =
                new TaskIdentities(context).lookup(launchState.request.task(), project.name());
        if (result instanceof TaskIdentities.Found found) {
            return found.identity().container();
        }
        try {
            return context.tasks()
                    .containerName(
                            project, launchState.request.task(), launchState.request.shortName());
        } catch (IllegalArgumentException unnamed) {
            // A name no task can have is refused by the start in its own words, before anything
            // is made; until then the name it would have had is only looked at.
            if (new TaskIdentities(context)
                    .newTaskRefusal(project.name(), launchState.request.task())
                    .isPresent()) {
                return org.fuin.porelo.runtime.ContainerName.of(
                        project, launchState.request.task());
            }
            throw unnamed;
        }
    }

    private @Nullable String centralRefusal(
            Project project, org.fuin.porelo.core.project.Repository repository) {
        if (launchState.centralUpToDate) {
            return null;
        }
        final OrganizationProjects.Placed placed;
        try {
            placed = projects.host(project.name());
        } catch (java.io.IOException ex) {
            return "this host's record of " + project.name() + " does not read: " + ex.getMessage();
        }
        if (placed == null) {
            // Not carried by this host's organization: no copy of central to be behind.
            return null;
        }
        final CentralFreshness.Follow asked = launchState.follow;
        return CentralFreshness.refusal(
                asked != null ? asked : () -> HostFollow.now(context),
                HostCentral.published(),
                project,
                placed,
                repository,
                java.time.Instant.now());
    }

    /**
     * What a shut vault refuses this start as: needed by its messages or its shell, else locked.
     */
    private StartRefusal vaultRefusal(final Project project) {
        return !project.mail().conversations().isEmpty()
                        || launchState.request.mode() == org.fuin.porelo.wire.TaskMode.SHELL
                ? StartRefusal.VAULT_NEEDED
                : StartRefusal.VAULT_LOCKED;
    }

    private void reserveTask(Project project, String container, PrintWriter err)
            throws java.io.IOException {
        launchState.reservationVaultRefusal = vaultRefusal(project);
        context.openIfShut(
                context.vault().exists() && context.recordedId(container) == null, true, err);
        launchState.enrolling = false;
        launchState.forgotten = false;
        launchState.reservation =
                new TaskReservations(context)
                        .start(project.name(), launchState.request.task(), container);
    }

    /**
     * Claims the caller's key for the task this start makes, before anything is made: a key that a
     * task of the project has or had refuses the start.
     */
    private void claimCallerKey(final Project project, final String container)
            throws java.io.IOException {
        final String key = launchState.callerKey;
        launchState.callerKeyMade = false;
        if (key == null) {
            return;
        }
        launchState.callerKeyClaim =
                new CallerKeyClaims(context).claim(project.name(), key, container);
    }

    /**
     * Claims the caller's key and, for a start that draws from a stock, draws the key: the oldest
     * certified key of exactly the purpose names the task and leaves the stock. The claim is made
     * first, so a start refused for its caller's key draws nothing.
     *
     * <p>A start that draws reserves the key's task name before the draw: the draw keeps the key in
     * the vault under the task's name, which a reservation made after it would read as another
     * task's.
     *
     * @return Whether the task's name is reserved already, by the draw.
     */
    private boolean claimCallerKeyAndDraw(final Project project, final PrintWriter err)
            throws java.io.IOException {
        final String purpose = launchState.certifiedAhead;
        launchState.drawn = null;
        launchState.drawnSpent = false;
        if (purpose == null) {
            claimCallerKey(project, startContainer(project));
            return false;
        }
        final String refused =
                certifiedAheadRefusal(
                        purpose, launchState.callerKey, launchState.request.named() != null);
        if (refused != null) {
            throw new StockUse(refused);
        }
        final KeyStock stock = KeyStock.of(context);
        // The refusal a shut vault gets is this start's own, known before the vault is asked.
        launchState.reservationVaultRefusal = vaultRefusal(project);
        // Only the vault holds a key's private half, and a start draws from a stock with one shut
        // no more than any other start that needs it.
        context.openIfShut(true, true, err);
        final java.util.Set<String> tried = new java.util.HashSet<>();
        while (true) {
            final java.util.Optional<KeyStock.Left> oldest =
                    stock.left(project.name(), purpose).stream()
                            .filter(each -> !tried.contains(each.name()))
                            .findFirst();
            if (oldest.isEmpty()) {
                break;
            }
            final String name = oldest.get().name();
            tried.add(name);
            if (new TaskIdentities(context).lookup(name, project.name())
                    instanceof TaskIdentities.Found) {
                // A task carries that name already: a key named so would take that task's place.
                continue;
            }
            launchState.request = launchState.request.withTask(name);
            claimCallerKey(project, startContainer(project));
            try {
                reserveTask(project, startContainer(project), err);
            } catch (final TaskReservations.ContainerNameTaken held) {
                // Another start, or what is left of one, holds the name: its key stays for a
                // later start, and the next oldest is looked at.
                releaseCallerKey();
                continue;
            }
            try {
                final java.util.Optional<KeyStock.Drawn> drawn =
                        stock.draw(project.name(), purpose, name, startContainer(project));
                if (drawn.isPresent()) {
                    launchState.drawn = drawn.get();
                    launchState.drawnProject = project.name();
                    launchState.drawnContainer = startContainer(project);
                    return true;
                }
            } catch (final KeyStock.VaultLocked locked) {
                releaseLease();
                releaseCallerKey();
                throw new org.fuin.porelo.vault.VaultException(
                        String.valueOf(locked.getMessage()), locked);
            }
            // That key cannot be used, or another start took it between the listing and the
            // draw: the name and the claim are freed and the next oldest is looked at.
            releaseLease();
            releaseCallerKey();
        }
        throw new NoCertifiedKey(project.name(), purpose);
    }

    /** A start that asked to draw from a stock and gave what cannot. */
    private static final class StockUse extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StockUse(final String message) {
            super(message);
        }
    }

    /**
     * Puts the key this start drew back into its stock when the container was not begun, so that a
     * start refused before it spent nothing. Best effort: a key that cannot be put back is lost to
     * the stock, and the refusal is still the start's answer.
     */
    /**
     * Takes the key this start drew as its certificate. One the checks refuse - a signer that is no
     * certifier any more, a key past its end - is dropped for good, not given back to be drawn
     * again.
     */
    private TaskCertification.Issued takenFromStock(
            final Project project, final KeyStock.Drawn drawn) {
        try {
            return TaskCertification.fromStock(
                    drawn,
                    System.getProperty("user.name", ""),
                    project.name(),
                    TaskCertifying.certifiers(context, project),
                    TaskCertification.validity(context),
                    java.time.Clock.systemUTC());
        } catch (TaskCertification.Refused refused) {
            launchState.drawn = null;
            KeyStock.of(context)
                    .discard(launchState.drawnProject, drawn, launchState.drawnContainer);
            throw refused;
        }
    }

    private void spendDrawn() {
        final KeyStock.Drawn drawn = launchState.drawn;
        if (drawn == null) {
            return;
        }
        // From here the container may exist, and the key is the task's: the stock keeps no copy.
        launchState.drawnSpent = true;
        launchState.drawn = null;
        KeyStock.of(context).spent(launchState.drawnProject, drawn);
    }

    private void giveBackDrawn() {
        final KeyStock.Drawn drawn = launchState.drawn;
        final String purpose = launchState.certifiedAhead;
        if (drawn == null || purpose == null || launchState.drawnSpent) {
            return;
        }
        launchState.drawn = null;
        try {
            KeyStock.of(context)
                    .giveBack(launchState.drawnProject, purpose, drawn, launchState.drawnContainer);
        } catch (RuntimeException ex) {
            // The stock keeps no copy of it: the person certifies another, which the refusal says.
        }
    }

    /**
     * Gives the claim of the caller's key back when this start made no task, as the name's claim is
     * withdrawn.
     */
    private void releaseCallerKey() {
        final CallerKeyClaims.Held held = launchState.callerKeyClaim;
        if (held == null || launchState.callerKeyMade && !launchState.forgotten) {
            return;
        }
        launchState.callerKeyClaim = null;
        try {
            held.free();
        } catch (java.io.IOException | RuntimeException ex) {
            // Best effort: a claim whose holder is gone is taken over by the next start.
        }
    }

    /**
     * The refusal of a start whose caller's key a task of the project has or had.
     *
     * @return The task that holds the key, or {@code null} when the start was not refused for it.
     */
    public CallerKeyClaims.@Nullable Used callerKeyUsed() {
        return launchState.callerKeyUsed;
    }

    private void releaseReservation() {
        try {
            releaseLease();
        } finally {
            // Only now: a key in the stock never names a task another start still holds, and the
            // name's reservation is gone before another start can draw the key.
            giveBackDrawn();
            releaseCallerKey();
        }
    }

    private void releaseLease() {
        final TaskReservations.Lease held = launchState.reservation;
        launchState.reservation = null;
        if (held != null) {
            try {
                if (!launchState.enrolling || launchState.forgotten) {
                    // Refused before it made anything, or with all it made taken back: its claim
                    // would only hold the project, the vault clear and the lockout.
                    // Best effort: a claim that cannot be ended stays unfinished, and the refusal
                    // is still the start's answer.
                    try {
                        held.withdraw();
                    } catch (java.io.IOException | RuntimeException ex) {
                        // Left as an unfinished start, which 'porelo task remove' ends.
                    }
                }
                held.close();
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    /**
     * Starts a task and reports every entered stage to its listener.
     *
     * @param notices Where what the start says goes, as it says it, and how it ended.
     * @param after The action once running.
     * @return How it ended.
     */
    public StartResult launch(StartNotices notices, AfterStart after) {
        launchState.credentialRefusal = null;
        launchState.callerKeyUsed = null;
        launchState.noCertifiedKey = null;
        steps.started(StartStep.Step.SOURCE);
        final StartNotices fed = new StepsFed(notices, steps);
        final NoticeWriter out = NoticeWriter.of(fed, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(fed, Notice.Stream.ERR);
        try {
            final LaunchReporter reporter = new LaunchReporter(fed, out, err);
            final StartResult result = launchSteps(reporter, after);
            // A start that failed once it made something said its end before its clean-up.
            if (!reporter.endSaid()) {
                fed.ended(result);
            }
            steps.finish(result.exitCode());
            // The start went on in 'default' whatever was answered; only now does the repository
            // go, and only when no task of 'default' is left on it.
            if (result.exitCode() != RETRY) {
                final NoticeWriter afterOut = NoticeWriter.of(notices, Notice.Stream.OUT);
                final NoticeWriter afterErr = NoticeWriter.of(notices, Notice.Stream.ERR);
                leaveDefaultIfSaid(afterOut, afterErr);
            }
            return result;
        } catch (TaskReservations.ContainerNameTaken ex) {
            launchState.nameTaken = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.NAME_TAKEN,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final CallerKeyClaims.Used ex) {
            launchState.callerKeyUsed = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.CALLER_KEY_USED,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final NoCertifiedKey ex) {
            launchState.noCertifiedKey = ex;
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.NO_CERTIFIED_KEY,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            false));
        } catch (final StockUse ex) {
            return ended(
                    notices,
                    new StartResult.Refused(
                            StartRefusal.WRONG_USE,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            true));
        } catch (final TaskReservations.LeftoverNotDeleted ex) {
            final StartResult.Failed failed =
                    new StartResult.Failed(
                            StartRefusal.LEFTOVER_NOT_DELETED, java.util.List.of(ex.detail()));
            steps.reasoned(failed.detail());
            return ended(notices, failed);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            launchState.credentialRefusal = new CredentialRefusal("", true, null);
            return ended(
                    notices,
                    new StartResult.Refused(
                            launchState.reservationVaultRefusal,
                            java.util.List.of(String.valueOf(ex.getMessage())),
                            true));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (RuntimeException ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            steps.finish(70);
            throw ex;
        } finally {
            releaseReservation();
            steps.clear();
        }
    }

    /** Hands a launch's end to its notices and ends its active stage with its exit code. */
    private StartResult ended(final StartNotices notices, final StartResult result) {
        notices.ended(result);
        steps.finish(result.exitCode());
        return result;
    }

    /**
     * A start's notices that also hand each line on the error stream to the start's steps, which
     * keep the first as the cause of a stage that fails. Printed text reaches them once its line is
     * ended, as a line printed whole did before.
     */
    private static final class StepsFed implements StartNotices {

        private final StartNotices notices;

        private final StartSteps steps;

        private final StringBuilder begun = new StringBuilder();

        StepsFed(final StartNotices notices, final StartSteps steps) {
            this.notices = notices;
            this.steps = steps;
        }

        /** {@inheritDoc} */
        @Override
        public void notice(final Notice notice) {
            if (notice.stream() == Notice.Stream.ERR) {
                if (notice.kind() == Notice.Kind.PRINTED) {
                    begun.append(notice.text());
                    int end;
                    while ((end = begun.indexOf("\n")) >= 0) {
                        steps.refusal(begun.substring(0, end));
                        begun.delete(0, end + 1);
                    }
                } else {
                    StartLines.lines(notice).forEach(steps::refusal);
                }
            }
            notices.notice(notice);
        }

        /** {@inheritDoc} */
        @Override
        public void ended(final StartResult result) {
            StartLines.lines(result).forEach(steps::refusal);
            notices.ended(result);
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }
    }

    private PrintWriter reporting(PrintWriter err) {
        return LaunchReporter.reported(err, steps);
    }

    private StartResult launchSteps(final LaunchReporter reporter, final AfterStart after)
            throws java.io.IOException {
        launchState.underway = new LaunchState.Underway();
        final java.util.Optional<StartResult> early = earlySteps(reporter);
        if (early.isPresent()) {
            return early.orElseThrow();
        }
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();

        final TaskRunner runner = context.tasks();
        final String container = startContainer(project);
        final TaskReservations.Lease claimed = launchState.reservation;
        if (claimed != null && claimed.made()) {
            // Another start made the task after this one found nothing to bring back, and its
            // finished attempt is the name's: going on, this start wrote its broker's token, pid
            // and socket over that start's, in the state directory both name, before its own
            // create failed on the taken name. Refused before anything of the task is touched.
            throw new TaskReservations.ContainerNameTaken(
                    container,
                    project.name(),
                    launchState.request.task(),
                    project.name(),
                    launchState.request.task());
        }
        runner.reserving(launchState.reservation);
        runner.onCreated(id -> launchState.createdId = id);
        // Until the task is handed on, a failure is a start that failed, which leaves nothing
        // running whether or not the task was to be kept.
        launchState.handedOver = false;
        launchState.launching = true;
        launchState.createdId = null;
        launchState.ownHelpers.clear();

        return startWithAgents(runner, container, reporter, after);
    }

    /**
     * The steps of a start before anything of the task is made, each refusing or going on in turn.
     *
     * @return The end, or {@link LaunchState#CARRY_ON} for a start that goes on.
     */
    private java.util.Optional<StartResult> earlySteps(final LaunchReporter reporter)
            throws java.io.IOException {
        final java.util.List<EarlyStep> inOrder =
                java.util.List.of(
                        this::refusedRequest,
                        this::heldStart,
                        this::readProject,
                        this::settleRepository,
                        this::sayTaskAndImage,
                        this::settleValuesAndBranch,
                        this::settleProjectEgress,
                        this::dryRun,
                        this::refusedByMachine,
                        this::settleToolSettings);
        for (final EarlyStep step : inOrder) {
            final java.util.Optional<StartResult> ended = step.take(reporter);
            if (ended.isPresent()) {
                return ended;
            }
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Refuses a new task's unattended run while the account's starts are held, before anything of
     * it is made.
     */
    private java.util.Optional<StartResult> heldStart(final LaunchReporter reporter) {
        final String held = runsUnattended() ? held() : null;
        return held == null
                ? LaunchState.CARRY_ON
                : java.util.Optional.of(reporter.refuse(StartRefusal.STARTS_HELD, true, held));
    }

    /**
     * Says whether this start runs its agent with nobody attached: it has a prompt and no attended
     * session takes it as its first turn.
     */
    private boolean runsUnattended() {
        return launchState.request.prompt() != null && opening() == null;
    }

    /**
     * Reads the account's holds; while one stands, keeps them for {@link #startsHeld()} and answers
     * the line a refused start says.
     *
     * @return The line, or {@code null} when nothing is held.
     */
    /**
     * Checks, for a new task, whether the account's starts are held before anything is asked of the
     * network, the vault or a credential: a held start is refused for the hold, not for a locked
     * vault after the restart that set it.
     *
     * @return true when this start runs an agent unattended and a hold stands; then {@link
     *     #startsHeld()} names it.
     */
    public boolean heldBeforeAnything() {
        return runsUnattended() && held() != null;
    }

    private @Nullable String held() {
        final java.util.List<StartsHolds.Hold> holds = new StartsHolds(context).holds();
        if (holds.isEmpty()) {
            return null;
        }
        startsHeld = holds;
        return StartsHolds.said(holds);
    }

    /** The holds a start was refused for, empty when it was not. */
    private java.util.List<StartsHolds.Hold> startsHeld = java.util.List.of();

    /**
     * Returns what held this start back, for the contract's StartsHeld.
     *
     * @return The holds, empty when the start was not refused for one.
     */
    public java.util.List<StartsHolds.Hold> startsHeld() {
        return startsHeld;
    }

    /** One early step of a start. */
    @FunctionalInterface
    private interface EarlyStep {

        /**
         * Takes the step.
         *
         * @param reporter Where it reports.
         * @return The end, or {@link LaunchState#CARRY_ON} to go on.
         * @throws java.io.IOException When the step cannot read or write what it needs.
         */
        java.util.Optional<StartResult> take(LaunchReporter reporter) throws java.io.IOException;
    }

    /** The message filter's check of a given file; {@code null} for the installed one. */
    private GivenScreen.@Nullable Filter givenFilter;

    /**
     * Takes the host's central state as holding the newest main, so a launch checks nothing of the
     * host's copy; a test puts this in where it measures something else.
     *
     * @return This launch.
     */
    TaskLaunch centralUpToDate() {
        launchState.centralUpToDate = true;
        return this;
    }

    /**
     * Screens given files by this instead of the installed message filter.
     *
     * @param filter The check.
     * @return This launch.
     */
    TaskLaunch screeningGivenBy(final GivenScreen.Filter filter) {
        this.givenFilter = java.util.Objects.requireNonNull(filter, "filter");
        return this;
    }

    private GivenScreen.Filter givenFilter() {
        final GivenScreen.Filter set = givenFilter;
        return set != null ? set : GivenScreen.installed(context);
    }

    /** Refuses a request whose options cannot go together, or a machine not set up for tasks. */
    private java.util.Optional<StartResult> refusedRequest(final LaunchReporter reporter) {
        final java.util.Optional<String> badShort =
                org.fuin.porelo.core.project.ShortName.refusal(launchState.request.shortName());
        if (badShort.isPresent()) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.WRONG_USE, false, "--short: " + badShort.orElseThrow()));
        }
        final String readingRefused = launchState.request.allRepositoriesRefusal();
        if (readingRefused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, readingRefused));
        }
        final String readOnlyRefused = launchState.request.readOnlyRefusal();
        if (readOnlyRefused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, readOnlyRefused));
        }
        final String resultRefused = launchState.request.resultRefusal();
        if (resultRefused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, resultRefused));
        }
        final String givenRefused = launchState.request.givenRefusal();
        if (givenRefused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, givenRefused));
        }
        if (launchState.request.screenGiven() && !launchState.request.given().isEmpty()) {
            final java.util.Optional<GivenScreen.Stopped> stopped =
                    GivenScreen.screen(givenFilter(), launchState.request.given());
            if (stopped.isPresent()) {
                return java.util.Optional.of(reporter.refuse(stopped.orElseThrow()));
            }
        }
        final String sessionEndRefused = launchState.request.sessionEndRefusal();
        if (sessionEndRefused != null) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, sessionEndRefused));
        }
        // Even remembering the project would leave state for a task this machine cannot create.
        if (!launchState.request.dryRun()) {
            final java.util.Optional<String> missingInit = TaskInit.missing(context);
            if (missingInit.isPresent()) {
                return java.util.Optional.of(
                        reporter.refuse(StartRefusal.NOT_SET_UP, false, missingInit.get()));
            }
        }
        return LaunchState.CARRY_ON;
    }

    /** Reads the project file, or the organization's when it judged one, and the task's name. */
    private java.util.Optional<StartResult> readProject(final LaunchReporter reporter)
            throws java.io.IOException {
        final LaunchState.Underway at = launchState.underway;
        Project project;
        java.nio.file.Path projectFile = launchState.request.projectFile();
        try {
            project = ProjectReader.read(projectFile);
            if (DefaultProject.is(project.name())) {
                final String refused = defaultRefuses();
                if (refused != null) {
                    return java.util.Optional.of(
                            reporter.refuse(StartRefusal.PROJECT_REFUSED, false, refused));
                }
                say(
                        reporter.notices(),
                        "project        "
                                + DefaultProject.NAME
                                + " - Porelo's settings: guarded, nothing reachable"
                                + " beyond the agent's provider, blocked connections refused");
            }

            // If the organization has a project of that name, the file its start judged wins - and
            // the one in the directory is not consulted at all, not preferred and not merged.
            final ProjectSource.Found found = ProjectSource.resolve(context, project.name());
            final boolean judged = found.outcome() == ProjectSource.Outcome.ORGANIZATION;
            if (judged) {
                projectFile = java.util.Objects.requireNonNull(found.file());
                launchState.verifiedAt = found.commit();
                project = ProjectReader.read(projectFile);
                say(
                        reporter.notices(),
                        "source         "
                                + launchState.verifiedAt
                                + " (the organization's, judged)");
            }

        } catch (ProjectException ex) {
            // A bad project file is the user's problem to fix, not a defect: report it as one line,
            // not as a stack trace.
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.PROJECT_REFUSED, false, String.valueOf(ex.getMessage())));
        }
        at.project(project);
        at.projectFile(projectFile);

        adopt(project, reporter.notices());
        final java.util.Optional<String> badName =
                new TaskIdentities(context)
                        .newTaskRefusal(project.name(), launchState.request.task());
        if (badName.isPresent()) {
            // Before the plan, the dry run and anything written. podman refuses such a name only
            // when the container is created, after the image is built and the policy, resolver and
            // sidecar are on disk - and those stayed behind, named for a task that never was.
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, false, badName.get()));
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Settles the repository the task works on, and, for a start that makes something, reserves the
     * task and checks its credentials.
     */
    private java.util.Optional<StartResult> settleRepository(final LaunchReporter reporter)
            throws java.io.IOException {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final java.nio.file.Path projectFile = at.projectFile();
        // After the task name and before the image, the plan and the dry run. Which repository the
        // work is for is the first thing about a task, and finding out later means finding out
        // somewhere else; the name is checked first only because a caller who got both wrong should
        // hear about what they typed before what they left out.
        final org.fuin.porelo.core.project.Repository repository;
        try {
            repository = chosenRepository(project);
        } catch (ProjectException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.WRONG_USE, false, String.valueOf(ex.getMessage())));
        }
        at.repository(repository);

        launchState.workedOn = repository;
        if (host.present()) {
            // A new task starts on central's newest main: the host follows first, and a copy
            // still behind refuses the start.
            final String behind = centralRefusal(project, repository);
            if (behind != null) {
                return java.util.Optional.of(
                        reporter.refuse(StartRefusal.CENTRAL_BEHIND, false, behind));
            }
        }
        if (DefaultProject.is(project.name()) && !launchState.namedInDefaultSaid) {
            // Once, however often a refused start is tried again on this launch.
            launchState.namedInDefaultSaid = true;
            sayNamedInDefault(reporter.notices(), repository.name());
        }

        if (!launchState.request.dryRun()) {
            if (!claimCallerKeyAndDraw(project, reporter.err())) {
                reserveTask(project, startContainer(project), reporter.err());
            }
            try {
                final StartRefusal credential =
                        credentialRefusal(project, projectFile, repository, reporter);
                if (credential != null) {
                    return java.util.Optional.of(said(credential));
                }
            } catch (ProjectException ex) {
                // The repository's own settings, as the dry run refuses them before its preview.
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.SETTINGS_REFUSED,
                                false,
                                String.valueOf(ex.getMessage())));
            }
            new ProjectRegistry(context.paths().projects().projectRegistry())
                    .remember(project.name(), projectFile.toAbsolutePath());
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Says what is started and settles the image: the repository's own settings, the preview of the
     * image, and the project with that image applied.
     */
    private java.util.Optional<StartResult> sayTaskAndImage(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final java.nio.file.Path projectFile = at.projectFile();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        steps.started(StartStep.Step.CHECKS);
        if (launchState.nameNote != null) {
            say(reporter.notices(), launchState.nameNote);
        }
        say(reporter.notices(), "task           " + launchState.request.task());
        say(reporter.notices(), "project        " + project.name());
        say(
                reporter.notices(),
                "repository     "
                        + repository.name()
                        + (repository.name().equals(project.name()) ? " (the project's own)" : ""));
        final AgentChoice.Wanted wanted =
                AgentChoice.wanted(launchState.request.agentName(), repository);
        if (wanted.source() == AgentChoice.Source.REPOSITORY
                && !launchState.startParts.parts().noAgent()) {
            say(
                    reporter.notices(),
                    "agent          " + wanted.name() + " (named for the repository)");
        }
        say(reporter.notices(), "security class " + project.securityClass().name().toLowerCase());
        // Chosen per repository, one source taken whole and named with where it came from: the
        // image
        // is built as root outside the task's firewall, so which file said what is not a detail.
        // A task that reads every repository has none open behind a gate: it pushes nothing.
        final boolean gated =
                !launchState.request.noGate()
                        && !launchState.request.reads()
                        && !launchState.request.dryRun();
        at.gated(gated);
        // A repository's own files in 'default' add to the project, the image aside: what they ask
        // of this machine is allowed once, as CanStart answers, before anything is built.
        final Project settled;
        try {
            settled = withOwnSettings(project, projectFile, repository, reporter.notices());
        } catch (ProjectException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.SETTINGS_REFUSED, true, String.valueOf(ex.getMessage())));
        }
        if (settled == null) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.SETTINGS_REFUSED, true));
        }
        at.settled(settled);
        final ImageChoice image;
        final ProjectException previewRefusal;
        final Project asDeclared = project;
        at.asDeclared(asDeclared);
        try {
            final ImageChoice.Preview preview =
                    allowedPreview(asDeclared, repository, reporter.notices());
            if (preview == null) {
                return java.util.Optional.of(reporter.refuse(StartRefusal.SETTINGS_REFUSED, true));
            }
            image = preview.choice();
            previewRefusal = preview.mirrorRefusal();
        } catch (ProjectException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.SETTINGS_REFUSED, true, String.valueOf(ex.getMessage())));
        }
        at.image(image);
        at.previewRefusal(previewRefusal);
        if (!gated && previewRefusal != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.SETTINGS_REFUSED,
                            true,
                            String.valueOf(previewRefusal.getMessage()),
                            MIRROR_IMAGE_AGE_DETAIL));
        }
        final Project applied = image.applyTo(settled, repository);
        at.project(applied);
        say(
                reporter.notices(),
                "base image     "
                        + applied.baseImage()
                        + "  (from "
                        + image.baseFrom()
                        // The fetch may bring another: then a second line names the one it runs on.
                        + (fetches(gated, settled, repository)
                                ? ", as it stands before the fetch"
                                : "")
                        + ")");
        if (image.snippetFrom() != null) {
            say(reporter.notices(), "image lines    from " + image.snippetFrom());
        }
        image.envFrom()
                .forEach(
                        (name, from) ->
                                say(
                                        reporter.notices(),
                                        "image env      " + name + " from " + from));
        say(reporter.notices(), "task image     " + applied.imageName());
        return LaunchState.CARRY_ON;
    }

    /** Settles the values the task is started with, its subagents and its forge branch. */
    private java.util.Optional<StartResult> settleValuesAndBranch(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        // Settled before anything exists, as the daemon's CanStart settles them: a value nothing
        // allows must never reach a task, and a start that names the wrong one hears it now.
        try {
            launchState.values = project.parameters().resolve(launchState.request.parameters());
            launchState.trailers = filledTrailers(project, repository);
        } catch (ProjectException ex) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage())));
        }
        launchState.values.forEach(
                (name, given) ->
                        say(
                                reporter.notices(),
                                "value          "
                                        + name
                                        + "="
                                        + String.join(",", given.values())
                                        + " ("
                                        + given.origin()
                                        + ")"));
        if (!settleSubagents(project, reporter.notices())) {
            return java.util.Optional.of(said(StartRefusal.WRONG_USE));
        }
        if (!launchState.request.noGate() && !launchState.request.reads()) {
            // Settled here, before anything exists, and kept with the task: a resume and a later
            // change to the project file leave it as it is.
            final String refused = settleForgeBranch(project, repository);
            if (refused != null) {
                return java.util.Optional.of(
                        reporter.refuse(StartRefusal.WRONG_USE, true, refused));
            }
            say(
                    reporter.notices(),
                    "branch         "
                            + launchState.forgeBranch
                            + (launchState.request.branch() == null
                                    ? ""
                                    : " (named with --branch)"));
        } else {
            final String refused = StartCheck.hostServicesWithoutAGate(project);
            if (refused != null) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.WRONG_USE,
                                true,
                                (launchState.request.allRepositories()
                                                ? "--all-repositories"
                                                : launchState.request.readOnly()
                                                        ? "--read-only"
                                                        : "--no-gate")
                                        + ": "
                                        + refused
                                        + (launchState.request.allRepositories()
                                                ? "; a task that reads them all has none"
                                                : launchState.request.readOnly()
                                                        ? "; a task that reads its repository has none"
                                                        : "; start it with its gate")));
            }
        }
        reporter.flushSaid();
        return LaunchState.CARRY_ON;
    }

    /** Settles what the project lets the task reach, each with where it came from. */
    private java.util.Optional<StartResult> settleProjectEgress(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        // Resolved here rather than at the point of use: a set name that does not exist is a
        // mistake in the project file, and the place to report one of those is beside the other
        // project-file errors - before an image is built, and where --dry-run can still see it.
        final java.util.Map<String, String> projectOrigins;
        try {
            projectOrigins =
                    EgressReport.projectEgress(at.project(), context.paths().egress().egressSets());
        } catch (org.fuin.porelo.shield.EgressSetException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.PROJECT_REFUSED, false, String.valueOf(ex.getMessage())));
        }
        at.projectOrigins(projectOrigins);
        return LaunchState.CARRY_ON;
    }

    /**
     * Says what a dry run would start, and ends it; a start that is no dry run goes on.
     *
     * @return The dry run's exit code, or {@link LaunchState#CARRY_ON} for a start that is no dry
     *     run.
     */
    private java.util.Optional<StartResult> dryRun(final LaunchReporter reporter) {
        if (!launchState.request.dryRun()) {
            return LaunchState.CARRY_ON;
        }
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        try (InstalledAgents agents = installedAgents.get()) {
            final AgentChoice.Choice choice =
                    launchState.startParts.parts().noAgent()
                            // None is asked for, so none is looked for.
                            ? new AgentChoice.Choice(
                                    null, null, "", AgentChoice.Source.OPTION, java.util.List.of())
                            : AgentChoice.considerAgent(
                                    context, agents, launchState.request.agentName(), repository);
            if (launchState.startParts.parts().noAgent()) {
                say(reporter.notices(), "agent          none, started with --no-agent");
            }
            // The provider it was found signed in to is the one its model is settled for.
            launchState.decision = choice;
            sayFoundWarnings(choice, reporter.notices());
            sayChoice(choice, reporter.notices());
            if (choice.refusal() == AgentChoice.AgentRefusal.SEVERAL_AGENTS) {
                say(
                        reporter.notices(),
                        "note           name an agent with --agent to include its hosts and refusals");
            } else if (choice.refusal() != null) {
                return java.util.Optional.of(
                        reporter.refuse(StartRefusal.AGENT_REFUSED, false, choice.detail()));
            }
            final InstalledAgent selected = choice.agent();
            if (selected != null && refusesSubagents(selected, reporter.notices())) {
                return java.util.Optional.of(said(StartRefusal.WRONG_USE));
            }
            // As the start refuses it; where several agents are installed none is chosen yet.
            if ((selected != null || choice.refusal() == null)
                    && refusesEffort(selected, reporter.notices())) {
                return java.util.Optional.of(said(StartRefusal.WRONG_USE));
            }
            SelectedProvider serving = null;
            if (selected != null) {
                // Refused as the start refuses it, in one line and 2: a provider the run
                // cannot use is the caller's to fix, not a defect to report.
                final SelectedProvider.Choice provider =
                        SelectedProvider.consider(
                                context.providers(),
                                selected.definition(),
                                launchState.request.providerName() != null
                                        ? launchState.request.providerName()
                                        : choice.provider());
                if (provider.refusal() != null) {
                    return java.util.Optional.of(
                            reporter.refuse(StartRefusal.AGENT_REFUSED, false, provider.detail()));
                }
                serving = provider.selection();
            }
            // As the start refuses it, so a dry run promises no start that would not come.
            if (refusesModel(selected, project, at.projectFile(), reporter.notices())) {
                return java.util.Optional.of(said(StartRefusal.AGENT_REFUSED));
            }
            EgressReport.reportReachable(
                    project,
                    ReviewerStart.reachable(
                                    launchState.startParts.parts(),
                                    selected,
                                    serving,
                                    at.projectOrigins())
                            .origins(),
                    EgressReport.refusals(selected, project),
                    ReviewerStart.started(launchState.startParts.parts(), project)
                            .egress()
                            .hostServices(),
                    org.fuin.porelo.app.base.ForgeFactsView.shown(context),
                    reporter.out());
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.AGENT_REFUSED, false, String.valueOf(ex.getMessage())));
        }
        if ((launchState.request.repository() == null || launchState.request.repository().isBlank())
                && !project.repositories().isEmpty()) {
            // Said, because otherwise a project-level plan reads as a task's. A repository adds
            // to this, so what a task actually reaches is this or more - never less.
            say(
                    reporter.notices(),
                    "note      this is what every repository of '"
                            + project.name()
                            + "' gets; name one with --repository to see what it adds");
        }
        reporter.flushSaid();
        return java.util.Optional.of(new StartResult.Previewed());
    }

    /**
     * Refuses a machine below podman's or OpenSSH's floor, or one whose commit hooks are not set.
     */
    private java.util.Optional<StartResult> refusedByMachine(final LaunchReporter reporter) {
        final java.util.Optional<String> tooOld = context.podman().unsupportedVersion();
        if (tooOld.isPresent()) {
            // Refused rather than run with less than the guarantees Porelo describes. podman 4 has
            // no pasta, so the git gate cannot bind loopback and the endpoint a task pushes to sits
            // on the operator's network. Ubuntu 24.04 LTS ships 4.9.3 and never will ship anything
            // newer - podman is in universe, and a stable release does not change major versions -
            // so this is a real refusal, and the way out is a newer distribution.
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.MACHINE_UNSUPPORTED, false, tooOld.get()));
        }

        // Beside podman's floor, before anything is made: otherwise this machine learns it from
        // whichever 'ssh-keygen -Y' fails first. One that cannot be read refuses nothing, and
        // doctor
        // says so.
        if (OpenSshFloor.ask(context.runner()) instanceof OpenSshFloor.TooOld old) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.MACHINE_UNSUPPORTED, false, old.refusal()));
        }

        if (!hooksReady(reporter.notices())) {
            return java.util.Optional.of(said(StartRefusal.MACHINE_UNSUPPORTED));
        }
        return LaunchState.CARRY_ON;
    }

    /** Settles which credential reads each tool repository, and the tool settings placed. */
    private java.util.Optional<StartResult> settleToolSettings(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        // Asked before anything of the task is made: a build that cannot reach the repositories
        // the project declares would ask the tool's default hosts, which the egress refuses.
        // Which repositories a credential reads is settled once, by their addresses and paths:
        // the settings are written for it, and the broker serves it.
        final java.util.List<PackagesNeed.Resolved> readBy;
        try {
            readBy = PackagesNeed.resolve(new NeedCredentials(context), project.toolRepositories());
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.TOOL_SETTINGS_REFUSED,
                            true,
                            "the credentials this machine records cannot be read, so the project's"
                                    + " tool repositories cannot be matched to one: "
                                    + ex.getMessage()));
        }
        at.readBy(readBy);
        final ToolSettings.Answer toolSettings =
                ToolSettings.ask(
                        project,
                        context.paths().adapters().roots(),
                        launchState.adapters,
                        context.limits(),
                        readBy.stream()
                                .filter(PackagesNeed.Resolved::brokered)
                                .map(each -> each.repository().name())
                                .collect(java.util.stream.Collectors.toSet()));
        if (toolSettings instanceof ToolSettings.Answer.Refused refused) {
            return java.util.Optional.of(
                    reporter.refuse(StartRefusal.TOOL_SETTINGS_REFUSED, true, refused.reason()));
        }
        at.toolFiles(((ToolSettings.Answer.Files) toolSettings).files());
        return LaunchState.CARRY_ON;
    }

    /**
     * Starts the task with the installed agents open: every check that needs an agent, then
     * everything made for the task, and the hand-over to {@code after}. A failure on the way is
     * said, and then cleaned up here.
     *
     * @return How it ended: {@link StartResult.Started} with the code of the agent's own run once
     *     {@code after} took it over.
     */
    private StartResult startWithAgents(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final AfterStart after) {
        try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
            final java.util.List<AgentStep> inOrder =
                    java.util.List.of(
                            () -> refusedAgentChoice(agents, reporter),
                            () -> refusedHost(reporter),
                            () -> refusedCredentialNames(reporter),
                            () -> settleDestinations(agents, reporter),
                            () -> refusedPurchases(agents, container, reporter),
                            () -> refusedAgentMode(agents, reporter),
                            () -> openWorkspace(reporter),
                            () -> settleFetchedImage(reporter),
                            () -> refusedGateless(reporter),
                            () -> settleLayers(agents, reporter),
                            () -> enrollAndRecord(agents, runner, container, reporter),
                            () -> wireBroker(container, reporter),
                            () -> settleEnvironment(agents, container, reporter),
                            () -> certifyAndStart(runner, container, reporter),
                            () -> startHelpers(runner, container, reporter),
                            () -> keepHostTokens(container, reporter),
                            () -> keepForReboot(container, reporter),
                            () -> beginRunAtPlace(runner, container, reporter));
            for (final AgentStep step : inOrder) {
                final java.util.Optional<StartResult> ended = step.take();
                if (ended.isPresent()) {
                    return ended.orElseThrow();
                }
            }

            // The task is up. What happens next - run the agent to completion, attach a terminal,
            // or simply say so - is the caller's, and it happens inside this scope on purpose: the
            // installed agents are a resource this owns, and the paths that follow a start use
            // them.
            // Only now that nothing can refuse the start: a record or an event of a start that then
            // failed would claim work that never ran.
            final LaunchState.Underway at = launchState.underway;
            // Read here, after the image read past the fetch replaced it.
            final Project project = at.project();
            final InstalledAgent selected = at.selected();
            recordStart(container, project.name(), selected, reporter.notices());
            steps.done(StartStep.Step.HELPERS);
            launchState.handedOver = true;
            releaseReservation();
            final StartNotices cleaningUp = reporter.notices();
            return new StartResult.Started(
                    after.started(
                            new Running(
                                    runner,
                                    agents,
                                    selected,
                                    container,
                                    at.environmentCache(),
                                    project,
                                    code -> cleanUp(runner, container, code, cleaningUp),
                                    launchState.model.model(),
                                    launchState.request.effort())));

        } catch (HostPerson.Refused ex) {
            launchState.hostRefusal = ex.getMessage();
            return failed(
                    runner,
                    container,
                    reporter,
                    ex.code() == StartRefusal.HOST_UNREACHABLE.exitCode()
                            ? StartRefusal.HOST_UNREACHABLE
                            : StartRefusal.HOST_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (TaskCertification.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.CERTIFICATION_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (StartsHolds.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.STARTS_HELD,
                    String.valueOf(ex.getMessage()));
        } catch (TaskCertificates.Refused ex) {
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.CERTIFICATES_REFUSED,
                    String.valueOf(ex.getMessage()));
        } catch (CredentialWiring.BrokerDown ex) {
            // Said where it happened; a start without the broker it asked for is no start.
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(runner, container, reporter, StartRefusal.BROKER_DOWN);
        } catch (McpWiring.Refused ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    ex.code() == StartRefusal.MCP_MISSING.exitCode()
                            ? StartRefusal.MCP_MISSING
                            : StartRefusal.MCP_FAILED,
                    String.valueOf(ex.getMessage()));
        } catch (ProfileNotKept ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.PROFILE_NOT_KEPT,
                    String.valueOf(ex.getMessage()));
        } catch (CommandException ex) {
            steps.dependencyFailed(ex.standardError());
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.COMMAND_FAILED,
                    String.valueOf(ex.getMessage()));
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            // "Several agents are installed" is a sentence for a person. Printed as an object it
            // reached an interface as a Java class name, which says nothing about what to do.
            return failed(
                    runner,
                    container,
                    reporter,
                    StartRefusal.AGENT_UNAVAILABLE,
                    String.valueOf(ex.getMessage()));
        } catch (RunStartRefused ex) {
            // Cleaned up where it refused; its caller answers with the refusal as it was.
            throw ex.refusal();
        } catch (Exception ex) {
            return failed(
                    runner, container, reporter, StartRefusal.START_FAILED, String.valueOf(ex));
        }
    }

    /** One step of a start once its agents are open. */
    @FunctionalInterface
    private interface AgentStep {

        /**
         * Takes the step.
         *
         * @return The end, or {@link LaunchState#CARRY_ON} to go on.
         * @throws Exception When the step fails; the start says it and cleans up.
         */
        java.util.Optional<StartResult> take() throws Exception;
    }

    /**
     * Says that a start failed once it began to make the task, and then cleans up what it made,
     * which says its own lines after: a task handed over and asked to be kept is kept.
     *
     * @param reason Why.
     * @param detail What a person is told about it, without Porelo's prefix.
     * @return The failure, its exit code the reason's.
     */
    private StartResult failed(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final StartRefusal reason,
            final String... detail) {
        return cleanedUpAfter(
                runner,
                container,
                reporter,
                new StartResult.Failed(reason, java.util.List.of(detail)),
                keptIfHanded());
    }

    /**
     * Says how a start that made something ended, and then cleans up what it made.
     *
     * @param result How it ended.
     * @param keep Whether the task is left as it is.
     * @return {@code result}, whose exit code a clean-up that fails keeps.
     */
    private StartResult cleanedUpAfter(
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter,
            final StartResult result,
            final boolean keep) {
        reporter.endNow(result);
        cleanUp(runner, container, result.exitCode(), keep, reporter.notices());
        return result;
    }

    /** Whether a start that failed keeps its task: only one handed over and asked to be kept. */
    private boolean keptIfHanded() {
        return launchState.handedOver && launchState.request.keep();
    }

    /** Refuses an agent that cannot hold the task's subagents, effort, model or credential. */
    private java.util.Optional<StartResult> refusedAgentChoice(
            final InstalledAgents agents, final LaunchReporter reporter)
            throws org.fuin.porelo.agent.api.AgentException {
        final LaunchState.Underway at = launchState.underway;
        // First, before a credential is looked at or anything is made: a task its agent cannot
        // hold to its number is not one to prepare.
        final InstalledAgent asked = select(agents);
        reportAgentChoice(reporter.notices());
        final String subagents = asked == null ? null : subagentsRefusal(asked);
        if (subagents != null) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.WRONG_USE, true, subagents));
        }
        // An effort the agent does not list would be refused by the agent, or dropped.
        final String effort = effortRefusal(asked);
        if (effort != null) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.WRONG_USE, true, effort));
        }
        // Settled with the provider and refused before anything is made: a model the agent has
        // no flag for would be dropped on the way in, attended or not, and the agent would
        // answer on its own default without a word.
        final String model =
                modelRefused(asked, at.project(), at.projectFile(), reporter.notices());
        if (model != null) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.AGENT_REFUSED, true, model));
        }

        credentials().reportStaleCredential(select(agents), reporter.out());

        final StartResult.Refused credential = credentialRefusal(select(agents));
        if (credential != null) {
            return java.util.Optional.of(credential);
        }
        return LaunchState.CARRY_ON;
    }

    /** Refuses a repository at a host this machine never met, or an upstream it cannot read. */
    private java.util.Optional<StartResult> refusedHost(final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        // Both modes that asked for the agent itself. UNATTENDED because nobody is watching, so
        // a warning is written into an empty room and the failure is found later by somebody
        // who did not start it. AGENT because the person asked for the agent's session: landing
        // them in an agent that cannot authenticate is the refusal below
        // - "the person who asked for an agent finds a bare prompt with nothing explaining
        // why" - one step later, after an image and a container have been built for it.
        //
        // SHELL is deliberately left warning. Working inside the container by hand is exactly
        // what it is for, and whether the agent could authenticate may not matter at all to
        // somebody who is only going to open a terminal.
        //
        // Refused here, before the gate, the image and the container: a refusal that left a
        // workspace and a held container behind would be the warning again with a different
        // exit code. Every other credential the project names, resolved before anything is
        // made: a destination nobody declared is a mistake in the project file, not something
        // to find inside the task.
        // A repository at a host this machine never met: refused here, as CanStart answers it.
        // It went ahead before, ssh refused the workspace's fetch, and the task ran without a
        // gate. The address the gate will use: '--upstream' when given, which the project file
        // does not name.
        // Not for a task that reads every repository: each is fetched by its own gate, which
        // names a host it has never met per repository and leaves only that one out.
        final String unmet =
                launchState.request.allRepositories()
                        ? null
                        : StartCheck.unknownHost(
                                context,
                                launchState.request.projectFile(),
                                launchState.request.repository(),
                                launchState.request.upstream());
        if (unmet != null && trustUnmet(unmet, reporter.notices())) {
            say(reporter.notices(), "trusted   " + unmet);
            reporter.flushSaid();
        } else if (unmet != null && launchState.offer != Offer.NOBODY) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.HOST_NEVER_MET, true));
        } else if (unmet != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.HOST_NEVER_MET,
                            true,
                            "this machine has never met "
                                    + unmet
                                    + ", where the repository is, so it stops"
                                    + " rather than deciding for you. See what it offers with 'porelo credentials trust-host "
                                    + unmet
                                    + "', confirm one against what its owner publishes, and start again."));
        }
        // The upstream read as the gate's clone will read it, before anything is made: a
        // refused key surfaced from the clone as "no git gate for this task", after the task
        // was half made (found on 2026-10-13).
        if (at.gated()) {
            final Project project = at.project();
            UpstreamProbe.Finding finding = upstreamFinding(project);
            if (finding != null && finding.refuses()) {
                finding = storeRefusedKey(finding, project, reporter.err());
            }
            if (finding != null && finding.refuses()) {
                launchState.unreadableUpstream = finding.answer();
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.UPSTREAM_UNREADABLE,
                                true,
                                StartCheck.said(finding.answer())));
            }
            if (finding != null) {
                // A mirror is there, so the task starts from it, as a refresh that fails
                // already lets it.
                warn(
                        reporter.notices(),
                        StartLines.PREFIX
                                + StartCheck.said(finding.answer())
                                + " This task starts from what the"
                                + " mirror holds, which may be behind, and approved work cannot go back until it is fixed.");
            }
        }
        return LaunchState.CARRY_ON;
    }

    /** Refuses a credential the run would point elsewhere, or names that become one variable. */
    private java.util.Optional<StartResult> refusedCredentialNames(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        // The run adds to what the project declares, and never takes one away or points it
        // elsewhere.
        final java.util.Map<String, String> declaredOrAdded =
                new java.util.LinkedHashMap<>(project.credentials());
        for (final java.util.Map.Entry<String, String> added :
                launchState.request.credentials().entrySet()) {
            final String declared = declaredOrAdded.get(added.getKey());
            if (declared != null && !declared.equals(added.getValue())) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.PROJECT_REFUSED,
                                false,
                                "the project already names credential '"
                                        + added.getKey()
                                        + "' for '"
                                        + declared
                                        + "'; a run adds credentials and cannot point one of the project's elsewhere"));
            }
            declaredOrAdded.put(added.getKey(), added.getValue());
        }
        at.declaredOrAdded(declaredOrAdded);
        // Here the project is the one this start reads, a repository's own settings merged in.
        final String names =
                StartCheck.namesRefused(
                        project.credentials().keySet(), launchState.request.credentials().keySet());
        if (names != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.PROJECT_REFUSED,
                            true,
                            names.substring(names.indexOf('\n') + 1)));
        }
        return LaunchState.CARRY_ON;
    }

    /** Opens a shut vault where needed and resolves each credential's destination. */
    private java.util.Optional<StartResult> settleDestinations(
            final InstalledAgents agents, final LaunchReporter reporter) throws Exception {
        final java.util.Map<String, String> declaredOrAdded =
                launchState.underway.declaredOrAdded();
        final java.util.Map<String, Destination> extras = new java.util.LinkedHashMap<>();
        // A shut vault is opened here, at a terminal, as 'porelo vault unlock' would: the
        // broker spends its tokens for the task's life. Only where this start reads it; without
        // a terminal the refusals below stay as they were.
        steps.started(StartStep.Step.CREDENTIALS);
        context.openIfShut(
                !declaredOrAdded.isEmpty()
                        || wiring().unavailableFor(select(agents))
                                != StartCredentials.State.PRESENT,
                true,
                reporter.err());
        // Unlocking can reveal a refused kind that the early check could not read.
        final StartResult.Refused credential = credentialRefusal(select(agents));
        if (credential != null) {
            return java.util.Optional.of(credential);
        }
        for (final java.util.Map.Entry<String, String> named : declaredOrAdded.entrySet()) {
            final org.fuin.porelo.vault.VaultEntry entry =
                    context.namedCredentials()
                            .map(stored -> stored.get(named.getKey()))
                            .orElse(null);
            final Destination destination =
                    Destination.resolve(
                            named.getValue(),
                            Destination.all(context.paths().xdg().data()),
                            context.providers(),
                            entry == null ? null : entry.type());
            if (destination == null) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.CREDENTIAL_REFUSED,
                                false,
                                "the project names credential '"
                                        + named.getKey()
                                        + "' for '"
                                        + named.getValue()
                                        + "', and no destination or provider of that name is declared here",
                                "nothing was created; declare it in "
                                        + context.paths().xdg().data().resolve("destinations")
                                        + ", or correct the project file"));
            }
            extras.put(named.getKey(), destination);
        }
        // A reviewer reads untrusted work: it is given none of them, each still checked above.
        launchState.extras =
                ReviewerStart.credentials(
                        launchState.startParts.parts(), java.util.Map.copyOf(extras));
        return LaunchState.CARRY_ON;
    }

    /** Tries once to buy each credential that has to be bought, before anything exists. */
    private java.util.Optional<StartResult> refusedPurchases(
            final InstalledAgents agents, final String container, final LaunchReporter reporter)
            throws Exception {
        final Project project = launchState.underway.project();
        // A credential that has to be bought is tried once before anything exists: an
        // authorization server that refuses or cannot be reached makes it as missing as a key
        // the vault lacks.
        // Only what the task is given: none is bought for one without the project's services.
        final java.util.Set<String> held =
                new java.util.LinkedHashSet<>(launchState.extras.keySet());
        final org.fuin.porelo.agent.api.InstalledAgent agentHere = select(agents);
        if (agentHere != null) {
            final String recorded = credentials().credentialName(agentHere);
            if (recorded != null) {
                held.add(recorded);
            }
        }
        for (final String name : held) {
            final String refused = purchaseRefused(name);
            if (refused == null) {
                continue;
            }
            if (ungrantedAuthorization(name)) {
                // Asked of a person too, not only said here: somebody else may be the one who
                // can grant it.
                AuthorizationsNeeded.raise(
                        context, name, container, project.name(), AuthorizationsNeeded.NEVER);
            }
            if (refusesWithoutCredential(launchState.request.mode())) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.CREDENTIAL_REFUSED,
                                false,
                                "credential '" + name + "': " + refused,
                                "nothing was created; a task that cannot buy its token would fail on its first"
                                        + " request"));
            }
            warn(
                    reporter.notices(),
                    StartLines.PREFIX
                            + "credential '"
                            + name
                            + "': "
                            + refused
                            + " - the task starts, and requests that"
                            + " need it will fail until the authorization server sells a token");
        }
        return LaunchState.CARRY_ON;
    }

    /** Refuses an agent session with no agent, or an opening its agent cannot take. */
    private java.util.Optional<StartResult> refusedAgentMode(
            final InstalledAgents agents, final LaunchReporter reporter) throws Exception {
        // A task asked to open the agent's session must have one. Before the workspace, the
        // image and the container: attaching a plain shell instead and recording the mode as
        // AGENT would say a task is something it is not, and the person who asked for an agent
        // finds a bare prompt with nothing explaining why.
        //
        // Only for AGENT. A SHELL task deliberately needs no agent - working inside the
        // container by hand is exactly what it is for.
        if (launchState.request.mode() == org.fuin.porelo.wire.TaskMode.AGENT
                && select(agents) == null
                && (launchState.retry = shellInstead("no agent to attach", launchState.offer))
                        != null) {
            return java.util.Optional.of(new StartResult.Ended(RETRY));
        }
        if (launchState.request.mode() == org.fuin.porelo.wire.TaskMode.AGENT
                && select(agents) == null) {
            final String wanted =
                    AgentChoice.wanted(launchState.request.agentName(), launchState.workedOn)
                            .name();
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.AGENT_MISSING,
                            false,
                            "no agent to attach"
                                    + (wanted == null
                                            ? "; none is installed here"
                                            : ": no agent called '" + wanted + "' is installed"),
                            "nothing was created; run with '--attach shell' for a terminal"
                                    + " without one"));
        }
        // An attended task given a prompt hands it to its agent as the session's first turn;
        // one whose agent cannot take it is refused here, before anything is made.
        if (refusesOpening(select(agents), reporter.notices())) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.WRONG_USE, true));
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Opens the task's workspace behind its gate, certifies it can be signed, and settles and reads
     * the branch it starts from.
     */
    private java.util.Optional<StartResult> openWorkspace(final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        final boolean gated = at.gated();
        if (gated) {
            steps.started(StartStep.Step.WORKSPACE);
        }
        if (gated) {
            final String branchHeld = branchHeldElsewhere(project);
            if (branchHeld != null) {
                launchState.heldElsewhere =
                        new BranchTaken(
                                launchState.request.task(),
                                java.util.Objects.requireNonNull(launchState.forgeBranch),
                                branchHeld);
                return java.util.Optional.of(
                        reporter.refuse(StartRefusal.BRANCH_TAKEN, true, branchHeld));
            }
        }
        workspace().forgeBranch(launchState.forgeBranch);
        final TaskWorkspace workspace =
                workspace().openWorkspace(project, gated, reporter.out(), reporter.err());
        at.workspace(workspace);
        // Refused here, as the start would refuse it after its broker holds the credential:
        // only an actual workspace needs a certificate, and it is known from this line on.
        if (agentMustCertify(workspace != null, host.present(), launchState.drawn != null)) {
            final java.util.List<String> certifiers = TaskCertifying.certifiers(context, project);
            if (!TaskCertifying.canCertify(
                            project.name(),
                            certifiers,
                            remoteCertifier(project.name(), true, certifiers),
                            starterAgent,
                            context.limits())
                    && !startsUncertified(reporter.notices())) {
                throw new TaskCertification.Refused(
                        TaskCertifying.noCertificate(
                                project.name(),
                                launchState.request.task(),
                                System.getProperty("user.name", ""),
                                certifiers,
                                repository.name()));
            }
        }
        final String earlier = workspace().refusal();
        if (earlier != null
                && (launchState.retry =
                                nameInstead(earlier, workspace().freeName(), launchState.offer))
                        != null) {
            return java.util.Optional.of(new StartResult.Ended(RETRY));
        }
        if (earlier != null) {
            return java.util.Optional.of(reporter.refuse(StartRefusal.EARLIER_WORK, true, earlier));
        }
        final ProjectException previewRefusal = at.previewRefusal();
        if (workspace == null && previewRefusal != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.SETTINGS_REFUSED,
                            true,
                            String.valueOf(previewRefusal.getMessage()),
                            MIRROR_IMAGE_AGE_DETAIL));
        }
        if (workspace != null) {
            // A project with no upstream: its mirror was cloned from the checkout once and the
            // refresh follows nothing, so a start from the checkout brings it up here, before
            // the branch is settled and scanned.
            final TaskBase fromCheckout = launchState.request.base();
            final java.nio.file.@Nullable Path checkout =
                    fromCheckout == null ? null : fromCheckout.checkout();
            if (fromCheckout != null
                    && checkout != null
                    && "CHECKOUT".equals(fromCheckout.source())) {
                final String behind =
                        workspace.gate().followCheckout(checkout, fromCheckout.branch());
                if (!behind.isEmpty()) {
                    warn(reporter.notices(), StartLines.PREFIX + behind);
                }
            }
            try {
                launchState.startingBranch =
                        TaskBase.select(
                                context,
                                project,
                                workspace.gate().mirror(),
                                launchState.request.base());
                if (launchState.startingBranch != null) {
                    workspace.startingFrom(launchState.startingBranch);
                    say(
                            reporter.notices(),
                            "starts from    "
                                    + launchState.startingBranch.branch()
                                    + " ("
                                    + launchState.startingBranch.phrase()
                                    + ")");
                    reporter.flushSaid();
                }
            } catch (ProjectException ex) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.WRONG_USE, true, String.valueOf(ex.getMessage())));
            }
            // The tree the agent gets, read here before it can: a resume does not come this
            // way, its tree is in the agent's hands already. The check says what it found.
            if (launchState.startingBranch != null
                    && !new SecretCheck(context, at.settled(), reporter.out(), reporter.err())
                            .check(
                                    repository.name(),
                                    workspace.gate().mirror(),
                                    "refs/heads/" + launchState.startingBranch.branch(),
                                    launchState.startingBranch.branch())) {
                return java.util.Optional.of(reporter.refuse(StartRefusal.SECRETS_FOUND, false));
            }
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Settles the image again from the file the fetch brought; only it can settle a refused
     * preview.
     */
    private java.util.Optional<StartResult> settleFetchedImage(final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        if (at.workspace() != null) {
            final Project asDeclared = at.asDeclared();
            final org.fuin.porelo.core.project.Repository repository = at.repository();
            ImageChoice fetched;
            try {
                try {
                    fetched = ImageChoice.of(context, asDeclared, repository);
                } catch (ImageChoice.NotAllowed ex) {
                    // The fetch brought the file, or changed it: asked here, as before it.
                    for (final var each : ex.toAllow()) {
                        say(
                                reporter.notices(),
                                "setting        " + RepositorySettingsText.line(each));
                    }
                    reporter.flushSaid();
                    if (!allowedImage(ex, asDeclared, repository, reporter.notices())) {
                        return java.util.Optional.of(
                                reporter.refuse(StartRefusal.SETTINGS_REFUSED, true));
                    }
                    say(
                            reporter.notices(),
                            "settings       image allowed for "
                                    + repository.name()
                                    + " of "
                                    + asDeclared.name()
                                    + " on this machine");
                    fetched = ImageChoice.of(context, asDeclared, repository);
                }
            } catch (ProjectException ex) {
                return java.util.Optional.of(
                        reporter.refuse(
                                StartRefusal.SETTINGS_REFUSED,
                                true,
                                String.valueOf(ex.getMessage())));
            }
            if (at.previewRefusal() != null || !fetched.equals(at.image())) {
                final Project project = fetched.applyTo(at.settled(), repository);
                at.project(project);
                say(
                        reporter.notices(),
                        "base image     "
                                + project.baseImage()
                                + "  (from "
                                + fetched.baseFrom()
                                + ", read after the fetch)");
                if (fetched.snippetFrom() != null) {
                    say(reporter.notices(), "image lines    from " + fetched.snippetFrom());
                }
                fetched.envFrom()
                        .forEach(
                                (name, from) ->
                                        say(
                                                reporter.notices(),
                                                "image env      " + name + " from " + from));
                say(reporter.notices(), "task image     " + project.imageName());
                reporter.flushSaid();
            }
            at.image(fetched);
        }
        return LaunchState.CARRY_ON;
    }

    /** Refuses a gated task whose gate did not open: it would reach nothing it asked for. */
    private java.util.Optional<StartResult> refusedGateless(final LaunchReporter reporter) {
        final LaunchState.Underway at = launchState.underway;
        final boolean gated = at.gated();
        final TaskWorkspace workspace = at.workspace();
        // Every mode: a shell without a gate cannot reach the host services either.
        final String gateless =
                gated && workspace == null
                        ? StartCheck.hostServicesWithoutAGate(at.project())
                        : null;
        if (gateless != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.GATE_NOT_OPEN,
                            false,
                            "nothing was created; "
                                    + gateless
                                    + ", since it did not open: fix what is said above"));
        }
        // No shell offered in its place: a shell without a gate has an empty workspace and
        // fixes nothing about what stopped the gate, which is said above.
        if (gated
                && workspace == null
                && launchState.request.mode() != org.fuin.porelo.wire.TaskMode.SHELL) {
            // An agent's work leaves through the gate. Started without one, it has an empty
            // workspace and nowhere to hand back what it does - which is how a task in
            // 'default' whose origin was over ssh started, worked on nothing and said exit 0. A
            // shell, which a person drives, still starts.
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.GATE_NOT_OPEN,
                            false,
                            "nothing was created; the agent would work in an empty workspace with nowhere to"
                                    + " hand its work back. Fix what is said above, or '--attach shell' starts a shell without"
                                    + " a gate"));
        }
        return LaunchState.CARRY_ON;
    }

    /** Settles the layers the task's image is built from. */
    private java.util.Optional<StartResult> settleLayers(
            final InstalledAgents agents, final LaunchReporter reporter) throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final org.fuin.porelo.runtime.ImageLayers layers;
        try {
            layers = layers(agents, at.project(), at.image(), reporter.notices());
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return java.util.Optional.of(
                    reporter.refuse(
                            StartRefusal.AGENT_UNAVAILABLE,
                            false,
                            String.valueOf(ex.getMessage())));
        }
        at.layers(layers);
        return LaunchState.CARRY_ON;
    }

    /**
     * Enrolls the task in the project's conversations and records, in its state directory, who
     * started it, where it runs and what it reads.
     */
    private java.util.Optional<StartResult> enrollAndRecord(
            final InstalledAgents agents,
            final TaskRunner runner,
            final String container,
            final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        final TaskWorkspace workspace = at.workspace();
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();
        final org.fuin.porelo.agent.api.InstalledAgent selected = select(agents);
        at.selected(selected);

        // Into the project's conversations before anything exists, and after every other
        // refusal: a task whose messages reach nobody is refused here, as a credential nobody
        // can reach is - and enrolled earlier, a start refused afterwards for something else
        // left its account at the transport with nothing to retire it. A task that reads
        // another task's work takes part in none, by the parts this start names: its record
        // is written only below.
        final TaskConversations conversations = new TaskConversations(context);
        launchState.enrolling = true;
        final String unreachable =
                conversations.enroll(
                        project,
                        container,
                        selected == null ? null : selected.definition().name(),
                        steps,
                        ReviewerStart.reviewing(launchState.startParts.parts()));
        if (unreachable != null) {
            return java.util.Optional.of(
                    reporter.refuse(
                            conversations.refusedWith() == StartRefusal.VAULT_NEEDED.exitCode()
                                    ? StartRefusal.VAULT_NEEDED
                                    : StartRefusal.CONVERSATIONS_UNREACHABLE,
                            true,
                            unreachable));
        }
        launchState.enrolledIn = project;
        // Only a task enrolled has an account there to retire.
        launchState.enrolledInConversations =
                !ReviewerStart.reviewing(launchState.startParts.parts());

        // The state directory has to exist before anything writes into it. start() also creates
        // it, but the credential proxy needs it first: it writes its socket, its token and its
        // pid there, and it has to be listening before the container exists.
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        Directories.create(state);
        // First, so a start that fails from here on is still found by its caller's key.
        TaskInventory.writeCallerKey(state, launchState.callerKey);
        final CallerKeyClaims.Held claimed = launchState.callerKeyClaim;
        if (claimed != null) {
            claimed.made();
            launchState.callerKeyMade = true;
        }
        // Beside the key: a task with a gate works at a push, one without has no place at all.
        launchState.recordedPlace =
                gatedAtStart()
                        ? launchState.runPlace != null
                                ? launchState.runPlace
                                : new RunPlace(
                                        launchState.startParts.parts(),
                                        RunPlace.otherThanOwn(
                                                project.name(),
                                                launchState.workedOn == null
                                                        ? null
                                                        : launchState.workedOn.name()),
                                        launchState.request.task())
                        : null;
        RunPlace.record(
                context, container, launchState.recordedPlace, launchState.startParts.parts());
        if (launchState.startingBranch != null && workspace != null) {
            launchState.startingBranch.writeTo(state);
            launchState.startingBranch.writeForGate(
                    workspace.gate().mirror(), launchState.request.task());
        }
        steps.recordIn(state);
        if (launchState.request.reads()) {
            // Written by the host before the container exists, which mounts it read only: once
            // enrolled, so a start refused here is ended as every other refused start is. A
            // task made read only is given its one repository the same way, into a directory
            // of its own kind. One that reads them all reads those this machine carries.
            steps.started(StartStep.Step.WORKSPACE);
            final TaskRepositories reading = new TaskRepositories(context.paths(), container);
            final SecretCheck secrets = new SecretCheck(context, project, out, err);
            final java.nio.file.Path into = reading.directory(launchState.request.readOnly());
            final java.util.List<String> readable =
                    launchState.request.readOnly()
                            ? workspace()
                                    .readAll(
                                            project,
                                            java.util.List.of(repository),
                                            into,
                                            secrets,
                                            out,
                                            err)
                            : workspace().readAll(project, into, secrets, out, err);
            if (secrets.refused()) {
                // The check said what it found.
                return java.util.Optional.of(
                        cleanedUpAfter(
                                runner,
                                container,
                                reporter,
                                reporter.refuse(StartRefusal.SECRETS_FOUND, false),
                                false));
            }
            if (readable.isEmpty()) {
                return java.util.Optional.of(
                        cleanedUpAfter(
                                runner,
                                container,
                                reporter,
                                reporter.refuse(
                                        StartRefusal.NOTHING_TO_READ,
                                        true,
                                        nothingToRead(
                                                launchState.request.readOnly(),
                                                repository.name(),
                                                project.name())),
                                false));
            }
        }
        steps.started(StartStep.Step.IMAGE);
        return LaunchState.CARRY_ON;
    }

    /**
     * Makes the task's mailbox and wiring, and starts its credential broker with its MCP route;
     * records the values and credentials it was started with.
     */
    private java.util.Optional<StartResult> wireBroker(
            final String container, final LaunchReporter reporter) throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final TaskWorkspace workspace = at.workspace();
        final org.fuin.porelo.agent.api.InstalledAgent selected = at.selected();
        final PrintWriter err = reporter.err();

        // The mailbox, which is not in the state directory and does not go with it: a
        // conversation survives stop, start and a machine restart, and only 'remove' ends it.
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        informed(project, container, true);

        at.taskWiring(
                new TaskWiring(
                        workspace == null ? null : gate().gateAddress(project, err),
                        workspace == null ? 0 : workspace.port(),
                        mailbox.box()));

        at.environmentCache(new java.util.LinkedHashMap<>());

        // An agent that can only address a URL still gets the broker on its socket: only the
        // listening end moves into the container's namespace, and that is a relay started after
        // the container exists.
        final SelectedProvider serving = credentials().provider(selected);
        at.serving(serving);
        launchState.servingName = serving == null ? null : serving.name();
        // Every destination carries where it came from, so the report at the end of this can
        // answer "who decided this" rather than only "what is open". The same composition the
        // egress editor shows, from the same method.
        final EgressReport.Reachable reachable =
                ReviewerStart.reachable(
                        launchState.startParts.parts(), selected, serving, at.projectOrigins());
        at.domains(new java.util.ArrayList<>(reachable.domains()));
        at.origins(new java.util.LinkedHashMap<>(reachable.origins()));

        // Whether the project's file allows the task an MCP endpoint is the daemon's to say;
        // when it does, the gateway is told the route before the broker starts, with its key
        // kept where the broker reads it.
        final McpWiring.Endpoint mcp =
                McpWiring.open(context, container, project.name(), launchState.startParts.parts())
                        .orElse(null);
        at.mcp(mcp);
        CredentialWiring.McpRoute mcpRoute = null;
        if (mcp != null) {
            mcpRoute =
                    new CredentialWiring.McpRoute(
                            McpWiring.destination(mcp.socket()),
                            TaskSecrets.mcpKeyEntry(container));
            final String unkept = new TaskSecrets(context).keepMcpKey(container, mcp.token());
            if (!unkept.isEmpty()) {
                throw new McpWiring.Refused(McpWiring.Refusal.KEY_NOT_KEPT, unkept);
            }
        }
        final CredentialWiring.CredentialPlumbing plumbing =
                wiring().startVault(
                                selected,
                                container,
                                launchState.extras,
                                mcpRoute,
                                reporter.out(),
                                err);
        at.plumbing(plumbing);
        if (mcp != null && plumbing == null) {
            throw new McpWiring.Refused(
                    McpWiring.Refusal.NO_GATEWAY,
                    "the gateway did not come up, so this task's MCP endpoint is unreachable");
        }
        if (!launchState.values.isEmpty()) {
            // With each value's origin, so a branch named from one can be traced back; fixed
            // for the task's life, as its environment is.
            final java.util.Map<String, Object> recorded = new java.util.LinkedHashMap<>();
            launchState.values.forEach(
                    (name, given) ->
                            recorded.put(
                                    name,
                                    java.util.Map.of(
                                            "values", given.values(), "origin", given.origin())));
            try {
                java.nio.file.Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState(container)
                                .resolve(TaskInventory.PARAMETERS_FILE),
                        org.fuin.porelo.wire.Json.write(recorded),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException ex) {
                warn(
                        reporter.notices(),
                        StartLines.PREFIX
                                + "could not record the values this task was started with: "
                                + ex.getMessage());
            }
        }
        if (!launchState.extras.isEmpty()) {
            // By name and destination, for anything that asks what the task holds; never a
            // token.
            final java.util.Map<String, Object> given = new java.util.LinkedHashMap<>();
            launchState.extras.forEach((name, destination) -> given.put(name, destination.name()));
            try {
                java.nio.file.Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState(container)
                                .resolve(TaskInventory.CREDENTIALS_FILE),
                        org.fuin.porelo.wire.Json.write(given),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException ex) {
                warn(
                        reporter.notices(),
                        StartLines.PREFIX
                                + "could not record which credentials this task holds: "
                                + ex.getMessage());
            }
            GrantRecord.record(
                    context, container, project.name(), launchState.extras.keySet(), err);
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Starts the package repositories' broker and fills the container's environment: the brokers',
     * the agent's and the values the task was started with.
     */
    private java.util.Optional<StartResult> settleEnvironment(
            final InstalledAgents agents, final String container, final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final java.util.Map<String, String> environmentCache = at.environmentCache();
        final SelectedProvider serving = at.serving();
        final CredentialWiring.CredentialPlumbing plumbing = at.plumbing();
        // The project's package repositories with a credential: read through a broker of their
        // own, which hands the task no token, only an address.
        final CredentialWiring.RepositoryPlumbing repositories =
                wiring().startRepositories(
                                ReviewerStart.repositories(
                                        launchState.startParts.parts(), at.readBy()),
                                container,
                                reporter.out(),
                                reporter.err());
        at.repositories(repositories);
        if (repositories != null) {
            environmentCache.putAll(repositories.environment());
        }
        // The agent's URL endpoint, or any other credential: those are always reached over the
        // URL.
        final boolean needsRelay =
                serving != null
                                && serving.route().endpoint()
                                        == org.fuin.porelo.agent.api.ProviderRoute.Endpoint.URL
                        || plumbing != null && plumbing.servesOthers();
        at.needsRelay(needsRelay);
        if (plumbing != null) {
            environmentCache.putAll(plumbing.environment());
            // Left reachable. Withholding it stopped every agent that checks the provider is up
            // before it starts, and what it kept in was the phantom token: random, task-scoped,
            // and worth nothing to the provider. The real credential is what must not get out,
            // and it never enters the container at all.
            say(
                    reporter.notices(),
                    "provider  "
                            + plumbing.upstreamHost()
                            + " reachable; the credential is not, only a task-scoped token");
        } else {
            environmentCache.putAll(environment(agents, reporter.notices()));
        }

        // The values it was started with, each under its declaration's variable; one declared
        // 'env: none' stays out. Fixed with the container, so a resume cannot change one.
        for (final var parameter : at.project().parameters().declared().values()) {
            final var given = launchState.values.get(parameter.name());
            if (given != null && parameter.env() != null) {
                environmentCache.put(parameter.env(), given.joined());
            }
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Certifies the task, completes its environment, says what it may reach and starts its
     * container.
     */
    private java.util.Optional<StartResult> certifyAndStart(
            final TaskRunner runner, final String container, final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final TaskWorkspace workspace = at.workspace();
        final org.fuin.porelo.agent.api.InstalledAgent selected = at.selected();
        final java.util.Map<String, String> environmentCache = at.environmentCache();
        final CredentialWiring.CredentialPlumbing plumbing = at.plumbing();
        final PrintWriter err = reporter.err();
        // Certified before its git is set up, so a task with a key signs from its first commit;
        // one whose starter's agent holds no certifier's key starts as it did, unsigned.
        final java.util.List<String> certifiers =
                workspace == null
                        ? java.util.List.of()
                        : TaskCertifying.certifiers(context, project);
        final KeyStock.Drawn drawn = launchState.drawn;
        final TaskCertification.Issued issued =
                drawn != null
                        ? takenFromStock(project, drawn)
                        : workspace == null
                                ? null
                                : TaskCertifying.atStart(
                                        project.name(),
                                        launchState.request.task(),
                                        System.getProperty("user.name", ""),
                                        certifiers,
                                        remoteCertifier(project.name(), host.present(), certifiers),
                                        starterAgent,
                                        TaskCertification.validity(context),
                                        java.time.Clock.systemUTC(),
                                        context.limits());
        at.issued(issued);
        // A host records each task's certificate and makes its forge token: it starts none
        // without one, since what it passes on is then vouched for by nobody - unless its root
        // switched on test mode, and the person said yes to that after the warning.
        // Refused where every refusal is, so what was started for it, its vault's broker
        // first, is cleaned up with it.
        if (workspace != null
                && issued == null
                && host.present()
                && !startsUncertified(reporter.notices())) {
            throw new TaskCertification.Refused(
                    TaskCertifying.noCertificate(
                            project.name(),
                            launchState.request.task(),
                            System.getProperty("user.name", ""),
                            certifiers,
                            java.util.Objects.requireNonNull(launchState.workedOn).name()));
        }
        if (workspace != null) {
            if (issued != null) {
                workspace.certified(issued.certificate().line());
            }
            environmentCache.putAll(workspace.environment(project, launchState.request.task()));
            if (ReviewerStart.reviewing(launchState.startParts.parts())) {
                // A reviewer's workspace reads its pinned ref and has no ref to push to.
                environmentCache.remove("PORELO_TASK_REF");
                environmentCache.remove("PORELO_BASE_BRANCH");
                environmentCache.putAll(
                        ReviewerStart.workspaceRefs(
                                launchState.startParts.parts(), launchState.request.task()));
            }
        }

        final java.util.Map<String, String> refusals = EgressReport.refusals(selected, project);
        // A reviewer's container gets no host service of the project, as no other host of it.
        final org.fuin.porelo.core.project.Project started =
                ReviewerStart.started(launchState.startParts.parts(), project);
        EgressReport.reportReachable(
                project,
                at.origins(),
                refusals,
                started.egress().hostServices(),
                org.fuin.porelo.app.base.ForgeFactsView.shown(context),
                reporter.out());
        runner.refusing(java.util.List.copyOf(refusals.keySet()));

        // Asked again right before the container: a restart while this start went on holds it too.
        // Refused where every refusal is, so what was started for it is cleaned up with it.
        final String heldNow = runsUnattended() ? held() : null;
        if (heldNow != null) {
            throw new StartsHolds.Refused(heldNow);
        }
        // What only this start knows: which agent, how somebody is meant to be involved, what
        // it was asked to do, its model and which ref its work goes to. Written before the
        // container runs, so a listing never reads a running task without it.
        writeProfile(
                container, selected, environmentCache.get("PORELO_TASK_REF"), reporter.notices());
        // The port is decided before this, so the firewall rule can name it; the gate itself
        // starts afterwards, because its log lives in the state directory that start() creates.
        // Starting it first silently failed to spawn at all.
        spendDrawn();
        runner.start(
                StartSpec.builder()
                        .project(started)
                        .repository(at.repository())
                        .commit(launchState.verifiedAt)
                        .container(container)
                        .layers(at.layers())
                        .environment(environmentCache)
                        .allowedDomains(at.domains())
                        .wiring(at.taskWiring())
                        .out(reporter.out())
                        .progress(steps)
                        .task(launchState.request.task())
                        .shortName(launchState.request.shortName())
                        .build());
        if (launchState.request.reads()) {
            // What it reads cannot be written, so it holds nothing to hand on: said from the
            // start, so a task killed before any stop asked it is still removed without asking.
            heldNothing(container);
        }

        // Once the container is up, and only one the broker gave a token for: a credential the
        // vault lacks, or one the broker never came up for, was given to nobody. Names only,
        // never a value: which entry, and where.
        final String projectName = project.name();
        launchState.extras.forEach(
                (entry, destination) -> {
                    if (plumbing != null
                            && plumbing.environment()
                                    .containsKey(
                                            "PORELO_TOKEN_"
                                                    + CredentialWiring.variableSuffix(entry))) {
                        EventLog.record(
                                context,
                                EventLog.CREDENTIAL,
                                projectName,
                                container,
                                entry
                                        + " for "
                                        + destination.name()
                                        + (launchState.request.credentials().containsKey(entry)
                                                ? ", given with --credential"
                                                : ", named by the project"));
                    }
                });
        return LaunchState.CARRY_ON;
    }

    /**
     * Places the tool settings and the agent's files, and starts every helper the task needs: its
     * relays, its builds watch, its gate, its MCP endpoint and its clearance watcher. What did not
     * come up says why where it failed; the start then fails as one whose set-up failed.
     */
    private java.util.Optional<StartResult> startHelpers(
            final TaskRunner runner, final String container, final LaunchReporter reporter)
            throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final Project project = at.project();
        final org.fuin.porelo.core.project.Repository repository = at.repository();
        final TaskWorkspace workspace = at.workspace();
        final org.fuin.porelo.agent.api.InstalledAgent selected = at.selected();
        final java.util.Map<String, String> environmentCache = at.environmentCache();
        final CredentialWiring.CredentialPlumbing plumbing = at.plumbing();
        final CredentialWiring.RepositoryPlumbing repositories = at.repositories();
        final boolean needsRelay = at.needsRelay();
        final TaskCertification.Issued issued = at.issued();
        final McpWiring.Endpoint mcp = at.mcp();
        final PrintWriter out = reporter.out();
        final PrintWriter err = reporter.err();
        final StartNotices notices = reporter.notices();
        final java.util.function.Supplier<java.util.Optional<StartResult>> setupFailed =
                () ->
                        java.util.Optional.of(
                                cleanedUpAfter(
                                        runner,
                                        container,
                                        reporter,
                                        new StartResult.Failed(
                                                StartRefusal.SETUP_FAILED, java.util.List.of()),
                                        false));
        // Beside the agent's files, and only in a container made now: one that comes back
        // keeps what it holds.
        if (!placeToolSettings(runner, container, at.toolFiles(), notices)) {
            return setupFailed.get();
        }
        // Before anything else is started for it: a setup that fails then leaves no relay or
        // gate behind, only the container and its broker, which stopping it ends.
        final java.util.List<org.fuin.porelo.agent.api.ContainerFile> inWorkspace =
                placeAgentFiles(runner, selected, container, environmentCache, notices);
        if (inWorkspace == null) {
            return setupFailed.get();
        }
        steps.at(container);
        steps.started(StartStep.Step.HELPERS);
        // A helper that did not come up fails the start: answered with 0, the task ran with
        // no endpoint or no gate, and nothing said so but a line in its log.
        // A socket agent's socket, too, is the relay's, bound inside the task once it runs:
        // a file mounted from the host is one the account could have replaced.
        if (plumbing != null
                && (needsRelay || plumbing.socketInTask())
                && !wiring().startRelay(
                                runner,
                                container,
                                plumbing.socket(),
                                needsRelay,
                                plumbing.socketInTask(),
                                out,
                                err)) {
            return setupFailed.get();
        }
        if (repositories != null
                && !wiring().startRepositoryRelay(
                                runner, container, repositories.socket(), out, err)) {
            return setupFailed.get();
        }

        // Before the gate, which is told whether it started: a watch that did not left the
        // gate expecting a build report that never came, and the agent waited for it.
        final org.fuin.porelo.core.project.Builds hostBuilds =
                BuildsWiring.hostBuilds(project, host.present(), projects);
        final BuildsWiring buildsWiring = new BuildsWiring(context, this::recordHelper);
        buildsWiring.owned = launchState.ownHelpers::add;
        final boolean buildsWatched =
                buildsWiring.start(
                        project,
                        repository,
                        container,
                        launchState.forgeBranch,
                        hostBuilds,
                        out,
                        err);

        if (workspace == null && issued != null) {
            // No gate reads it, but a listing says the task is certified and a renewal finds it.
            certifiedGate(container, issued, hostPushRepository(project, repository));
        }
        if (workspace != null) {
            if (!gate().reviewer(ReviewerStart.reviewing(launchState.startParts.parts()))
                    .pushing(ReviewerStart.pushing(launchState.startParts.parts()))
                    .reading(launchState.reads)
                    .requiring(launchState.trailers)
                    .followingBuilds(BuildsWiring.follows(project, hostBuilds))
                    .watchingBuilds(buildsWatched)
                    .startGate(
                            runner,
                            workspace,
                            at.taskWiring().gateAddress(),
                            container,
                            launchState.request.task(),
                            project,
                            launchState.forgeBranch,
                            issued == null
                                    ? null
                                    : certifiedGate(
                                            container,
                                            issued,
                                            hostPushRepository(project, repository)),
                            out,
                            err)) {
                return setupFailed.get();
            }
            final boolean prepared =
                    workspace()
                            .prepareWorkspace(
                                    runner, workspace, container, environmentCache, out, err);
            if (!prepared && launchState.startingBranch != null) {
                return setupFailed.get();
            }
        }
        if (mcp != null) {
            // Where the gate starts, and as it does; the task counts as started with it only
            // once it said 'ready'.
            recordHelper(
                    McpWiring.HELPER,
                    McpWiring.start(context, mcp),
                    java.util.Map.of(),
                    TaskHelpers.AFTER);
            say(reporter.notices(), "mcp       " + mcp.socket() + McpWiring.PATH);
            reporter.flushSaid();
        }
        if (!placeWorkspaceFiles(runner, selected, container, inWorkspace, notices)) {
            return setupFailed.get();
        }

        reporter.blank();

        // A watcher that did not come up fails the start as any helper does: only warned
        // about, the task ran with nobody to ask about a blocked connection.
        if (!clearance().startClearance(runner, project, container, out, err)) {
            return setupFailed.get();
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Keeps a host's task key and forge token, and the certificate past the task: refused here, a
     * start is removed rather than kept, since nobody worked in it yet.
     */
    private java.util.Optional<StartResult> keepHostTokens(
            final String container, final LaunchReporter reporter) throws Exception {
        final LaunchState.Underway at = launchState.underway;
        final TaskWorkspace workspace = at.workspace();
        final TaskCertification.Issued issued = at.issued();
        // A host's two refusals, its kept key and its forge token, before anything records the
        // task as one to bring back: refused after, the next start resumed it without either.
        // A start refused here is removed, not kept, since nobody worked in it yet.
        launchState.discarding = true;
        if (issued != null) {
            // Without its key in the vault the gate cannot sign: say so, as for the tokens.
            final String unsigned =
                    new TaskSecrets(context)
                            .keepSigning(
                                    container,
                                    new TaskSecrets.Signing(
                                            issued.key().seedBase64(),
                                            issued.certificate().line()));
            if (!unsigned.isEmpty()) {
                say(reporter.notices(), "signing   " + unsigned);
            }
            // Taken only once its key is kept, which is what has a removal end it: taken
            // earlier, a start that failed on the way left it live until its certificate ran
            // out.
            if (workspace != null && host.present() && !launchState.startParts.parts().noAgent()) {
                if (!unsigned.isEmpty()) {
                    throw new TaskCertification.Refused(
                            "this host makes a task's forge token only when the task's key is"
                                    + " kept, which is how its removal ends the token: "
                                    + unsigned);
                }
                final String forgeToken =
                        host.start(launchState.request.task(), issued.certificate().line());
                if (!forgeToken.isEmpty()) {
                    final String unkeptToken =
                            new TaskSecrets(context).keepForgeToken(container, forgeToken);
                    if (!unkeptToken.isEmpty()) {
                        say(reporter.notices(), "forge     " + unkeptToken);
                    }
                }
            }
            // Kept past the task, so a signature by its plain key is traced to whoever vouched.
            try {
                new TaskCertificateRecords(context)
                        .keep(
                                launchState.request.task(),
                                System.getProperty("user.name", ""),
                                issued.certificate());
            } catch (java.io.IOException ex) {
                say(
                        reporter.notices(),
                        "trace     the certificate is not kept: " + ex.getMessage());
            }
        } else if (workspace != null
                && host.present()
                && !launchState.startParts.parts().noAgent()
                && startsUncertified(reporter.notices())) {
            // The host's test mode, said and agreed to above: an empty input asks for it, and
            // the host refuses it unless its root's switch holds.
            final String forgeToken = host.startUncertified(launchState.request.task());
            if (!forgeToken.isEmpty()) {
                final String unkeptToken =
                        new TaskSecrets(context).keepForgeToken(container, forgeToken);
                if (!unkeptToken.isEmpty()) {
                    say(reporter.notices(), "forge     " + unkeptToken);
                }
            }
        }
        launchState.discarding = false;
        return LaunchState.CARRY_ON;
    }

    /**
     * Keeps what brings the task back after a reboot: its resume record, its description and its
     * tokens.
     */
    private java.util.Optional<StartResult> keepForReboot(
            final String container, final LaunchReporter reporter) throws Exception {
        writeResumeRecord(container, reporter.notices());
        // What brings it back after a reboot: its description and records saved where a reboot
        // does not reach, and its two tokens in the vault. A task that cannot keep them runs,
        // and says so.
        new TaskState(context).save(container);
        final String unkept =
                new TaskSecrets(context)
                        .keep(
                                container,
                                TaskSecrets.fromRuntime(
                                        context.paths().tasks().containerState(container)),
                                () -> existingTasks(container));
        if (!unkept.isEmpty()) {
            say(reporter.notices(), "reboot    " + unkept);
        }
        final McpWiring.Endpoint mcp = launchState.underway.mcp();
        if (mcp != null) {
            // Again, now that its container exists: a start beside this one that kept its
            // tokens before then pruned the key as a gone task's.
            final String mcpUnkept = new TaskSecrets(context).keepMcpKey(container, mcp.token());
            if (!mcpUnkept.isEmpty()) {
                say(reporter.notices(), "mcp       " + mcpUnkept);
            }
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Begins the task's run at its pull request or at another task's waiting push, pinned at the
     * head it was named for; refused, the task is cleaned up and the refusal thrown.
     */
    private java.util.Optional<StartResult> beginRunAtPlace(
            final TaskRunner runner, final String container, final LaunchReporter reporter)
            throws Exception {
        final StartNotices notices = reporter.notices();
        final int placeRefused = StartRefusal.RUN_PLACE_NOT_REACHED.exitCode();
        // Its run at a pull request or at another task's waiting push starts once its gate, its
        // recorded place and its mailbox exist, and before its agent runs, so the agent's
        // first look finds the conversation.
        if (launchState.recordedPlace != null) {
            try {
                launchState.runStarts.begin(container, launchState.recordedPlace);
            } catch (RuntimeException refused) {
                cleanUp(runner, container, placeRefused, false, notices);
                throw new RunStartRefused(refused);
            }
            final String unmoved =
                    atPinnedHead(
                            runner,
                            container,
                            launchState.recordedPlace,
                            launchState.underway.environmentCache());
            if (unmoved != null) {
                cleanUp(runner, container, placeRefused, false, notices);
                throw new RunStartRefused(new RunStarts.Refused(unmoved, null));
            }
            // The push may have moved between the start's check and its run's pin: the head
            // pinned is the one compared, so a commit nobody named is never what is tried.
            final String moved =
                    movedSinceNamed(
                            context.paths().tasks().containerState(container),
                            launchState.startParts.commit());
            if (moved != null) {
                cleanUp(runner, container, placeRefused, false, notices);
                throw new RunStartRefused(new RunStarts.Refused(moved, null));
            }
        }
        return LaunchState.CARRY_ON;
    }

    /**
     * Takes the parts and place a start that brings a task back was given. Its parts never change:
     * a start naming other parts than the task recorded is refused as {@code RightsChanged}, and
     * one naming none keeps them. Its place stays too, but for a task at its own gate push moved to
     * its own pull request, which is then recorded. Porelo's own start rules are held against the
     * recorded parts again, so nothing that leads out is added to a task that reads another's work.
     *
     * @return Why it is refused, or null when the task may come back there.
     */
    private @Nullable String broughtBackAt(final String container) throws java.io.IOException {
        launchState.partsRefused = null;
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final org.fuin.porelo.gate.review.TaskParts kept;
        try {
            final org.fuin.porelo.gate.review.TaskParts inState = RunPlace.partsIn(state);
            kept =
                    inState != null
                            ? inState
                            : RunPlace.partsIn(context.paths().tasks().taskRecord(container));
        } catch (IllegalStateException ex) {
            return "its record of what it may do does not read, so it is not started: "
                    + ex.getMessage();
        }
        if (kept == null) {
            return "it has no record of what it may do, as a task made by an older Porelo has"
                    + " none; remove it and start a new task";
        }
        final java.util.Optional<org.fuin.porelo.gate.review.TaskParts.Broken> broken =
                StartRules.broken(
                        kept,
                        !launchState.request.credentials().isEmpty(),
                        launchState.request.clearance());
        if (broken.isPresent()) {
            launchState.partsRefused = new PartsRefused(broken.get());
            return StartRules.said(broken.get());
        }
        // A part the start does not name keeps the recorded one; only a part named otherwise is
        // a change.
        if (launchState.startParts.asked().changes(kept)) {
            launchState.partsRefused = new PartsRefused(null);
            return "RightsChanged: what it may do was fixed when it was first started and stays as"
                    + " it was; start a new task for other rights";
        }
        final RunPlace given = launchState.runPlace;
        if (given == null) {
            return null;
        }
        final RunPlace recorded = RunPlace.readFrom(state);
        if (recorded == null) {
            launchState.partsRefused = new PartsRefused(null);
            return "RightsChanged: it was started without a gate and has no place to work at;"
                    + " start a new task for one";
        }
        // The same place, whatever its run pinned there.
        if (java.util.Objects.equals(given.repository(), recorded.repository())
                && given.name().equals(recorded.name())
                && java.util.Objects.equals(given.pullRequest(), recorded.pullRequest())) {
            return null;
        }
        if (kept.worksOnItsOwn()
                && recorded.pullRequest() == null
                && given.pullRequest() != null
                && given.parts().worksOnItsOwn()) {
            // Its own gate push moved to its own pull request, with the parts it has.
            new RunPlace(kept, null, given.name(), null, given.pullRequest()).writeTo(state);
            return null;
        }
        launchState.partsRefused = new PartsRefused(null);
        return "RightsChanged: it works at "
                + (recorded.pullRequest() != null ? recorded.pullRequest() : "its gate push")
                + ", which stays as it was; start a new task for another place";
    }

    /**
     * Moves the workspace of a task that reads another task's work to the head its run was just
     * pinned to, before its agent runs.
     *
     * @param runner Runs it in the container, as the agent's user.
     * @param container The task's container, running.
     * @param place The place its run began at.
     * @param environment What the start hands the container; empty where the container has it.
     * @return Why the workspace could not be moved, naming it, or {@code null} when it stands at
     *     the head or the place is no reviewer's.
     */
    /**
     * Says why a run pinned at another head than the commit its start named does not go on, as the
     * gate's refusal of a push that moved since its review.
     *
     * @param state The task's state directory, where its run recorded the head it pinned.
     * @param commit The commit the start named, or {@code null} when it named none.
     * @return The refusal, or {@code null} when none was named or the pinned head is it.
     */
    static @Nullable String movedSinceNamed(final Path state, final @Nullable String commit) {
        if (commit == null) {
            return null;
        }
        final @Nullable RunPlace recorded = RunPlace.readFrom(state);
        final RunPlace.@Nullable Pin pin = recorded == null ? null : recorded.pinned();
        final String head = pin == null ? "" : pin.head();
        if (commit.equals(head)) {
            return null;
        }
        return org.fuin.porelo.wire.Json.write(
                java.util.Map.of(
                        "refused",
                        "PlaceUnreadable",
                        "reason",
                        "MovedSinceReview",
                        "detail",
                        "the push has moved since the commit named; its run was pinned at "
                                + (head.isEmpty() ? "no head" : head)));
    }

    private @Nullable String atPinnedHead(
            final TaskRunner runner,
            final String container,
            final RunPlace place,
            final java.util.Map<String, String> environment) {
        if (!place.parts().readsAnothersWork()) {
            return null;
        }
        final Path log =
                context.paths().tasks().containerState(container).resolve("workspace-pinned.log");
        int code;
        try {
            code =
                    runner.execute(
                            container,
                            environment,
                            TaskWorkspace.pinnedHeadCommand(),
                            log,
                            context.limits().services(java.time.Duration.ofMinutes(2)));
        } catch (RuntimeException ex) {
            // A runtime that could not run it, or a fetch past its time, leaves the head unreached.
            code = -1;
        }
        return code == 0
                ? null
                : "the workspace "
                        + TaskWorkspace.MOUNT
                        + " of "
                        + container
                        + " could not be moved to the head its run was pinned to, see "
                        + log;
    }

    /** A run's start that refused once the task was made, which is cleaned up already. */
    private static final class RunStartRefused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** Not serialized: answered where it is caught. */
        private final transient RuntimeException refusal;

        RunStartRefused(final RuntimeException refusal) {
            super(refusal.getMessage(), refusal, false, false);
            this.refusal = refusal;
        }

        RuntimeException refusal() {
            return refusal;
        }
    }

    /**
     * Runs the agent against the prompt this task was started with.
     *
     * <p>In the launch rather than in the CLI, because a task started over the socket is as
     * unattended as one started at a terminal and has to do the same thing. What stays in the CLI
     * is the rendering: the agent formats its own log for a person, and a socket has no person on
     * the far end - only the file, which {@code Tail} already serves.
     *
     * @param runner Runs the container.
     * @param selected The agent, or {@code null} when none is installed.
     * @param container Container name.
     * @param environment What the container was given, so the agent runs with the same.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.Started} with the agent's own exit code, or why it did not run.
     */
    public StartResult runAgent(
            TaskRunner runner,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            StartNotices notices) {
        return runAgentOnly(runner, selected, container, environment, notices, true);
    }

    /**
     * Runs the agent as {@link #runAgent(TaskRunner, InstalledAgent, String, java.util.Map,
     * StartNotices)} does, and says how it ended before its step ends: a refusal is said before the
     * step's own failed line.
     *
     * @param endStarted Whether a run that went through is said to have ended here; one that did
     *     not go through always is.
     */
    private StartResult runAgentOnly(
            final TaskRunner runner,
            final @Nullable InstalledAgent selected,
            final String container,
            final java.util.Map<String, String> environment,
            final StartNotices notices,
            final boolean endStarted) {
        NoAgent.requireAgent(context, container);
        if (runPrompt() == null) {
            final StartResult result =
                    runAgentSteps(runner, selected, container, environment, notices);
            if (endStarted || !(result instanceof StartResult.Started)) {
                notices.ended(result);
            }
            return result;
        }
        steps.at(container);
        steps.started(StartStep.Step.AGENT);
        try {
            steps.recordIn(context.paths().tasks().containerState(container));
            final StartNotices fed = new StepsFed(notices, steps);
            final StartResult result = runAgentSteps(runner, selected, container, environment, fed);
            // Said first, as a launch says its end: the refusal, then the step's failed line.
            if (endStarted || !(result instanceof StartResult.Started)) {
                fed.ended(result);
            }
            steps.finish(result.exitCode());
            return result;
        } catch (RuntimeException ex) {
            steps.reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            steps.finish(StartRefusal.START_FAILED.exitCode());
            throw ex;
        } finally {
            steps.clear();
        }
    }

    /**
     * Has the lines of this start's run sent as it writes them, as the agent shows them.
     *
     * @param lines Where each line goes; may block, which never holds the run.
     */
    public void followRun(java.util.function.Consumer<String> lines) {
        launchState.runLines = lines;
    }

    /**
     * Returns what this start's own run answered, read at its end.
     *
     * @return The result, or {@code null} when this start ran no agent.
     */
    public @Nullable RunResult runResult() {
        return launchState.runResult;
    }

    /**
     * Says whether this start's own agent run began: its log restarted and its time limit open.
     *
     * @return {@code false} when the start ran no agent, or one refused before its run began.
     */
    public boolean runBegun() {
        return launchState.runBegun;
    }

    /**
     * Returns how many of the run's lines were not sent to a caller that read too slowly.
     *
     * @return The count, 0 when nothing was followed or all was sent.
     */
    public long runLinesDropped() {
        return launchState.runLinesDropped;
    }

    /**
     * Ends a run whose time limit passed as a stop ends a task: only the podman exec client was
     * ended, and the agent in the container went on, unbounded and unrecorded. The end is recorded
     * first, so a fleet view never sees the task stopped without knowing why, and only by the stop
     * that stops it running: a task somebody stopped just before was stopped by them, not by its
     * limit.
     *
     * @param context The machine.
     * @param container The task.
     * @param minutes The limit that passed.
     * @param notices Where a failure is said, and what the stop left running.
     * @return Whether the stop went through: a task stopped, with nothing of it left running.
     */
    public static boolean endAtLimit(
            PoreloContext context, String container, int minutes, StartNotices notices) {
        try {
            final TaskControl.Stopped stopped =
                    new TaskControl(context)
                            .stopRunning(
                                    container,
                                    () -> recordEndAtLimit(context, container, minutes, notices));
            return reportStop(stopped, notices) && stopped.outcome() == TaskControl.Outcome.STOPPED;
        } catch (RuntimeException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "the task could not be stopped at its time limit, and its agent may"
                            + " still run: "
                            + ex.getMessage());
            return false;
        }
    }

    private void settleLimit(
            String container,
            String run,
            boolean settled,
            int code,
            boolean answered,
            StartNotices notices) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        // A stop at the limit that went through closed it; what it left behind is cleaned up too.
        final boolean stoppedAtLimit =
                !settled
                        && !launchState.leftOpen
                        && code == TIMED_OUT
                        && RunLimit.endedRun(state, run);
        if (!settled && !stoppedAtLimit) {
            RunLimit.released(state, run);
            return;
        }
        try {
            if (!reads(container)) {
                RunLimit.closed(state, run);
                return;
            }
            // Its clean-up comes once the run was shown, or is left to what settles a run.
            RunLimit.closing(state, run, code);
            if (answered && !launchState.leftOpen) {
                launchState.uncleaned = run;
            } else {
                RunLimit.released(state, run);
            }
        } catch (java.io.IOException ex) {
            RunLimit.released(state, run);
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not close this run's time limit: "
                            + ex.getMessage());
        }
    }

    private static void recordEndAtLimit(
            PoreloContext context, String container, int minutes, StartNotices notices) {
        try {
            RunLimit.ended(
                    context.paths().tasks().containerState(container),
                    minutes,
                    java.time.Instant.now());
        } catch (java.io.IOException | RuntimeException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record the end at its time limit: "
                            + ex.getMessage());
        }
    }

    private StartResult runAgentSteps(
            TaskRunner runner,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            StartNotices notices) {
        // Every run passes here, one from a task's inbox included: none runs while a hold stands.
        final String heldRun = held();
        if (heldRun != null) {
            return new StartResult.Refused(
                    StartRefusal.STARTS_HELD, java.util.List.of(heldRun), false);
        }
        // What a run of this call says, never what an earlier call's did.
        launchState.runResult = null;
        launchState.runBegun = false;
        launchState.leftOpen = false;
        launchState.uncleaned = null;
        launchState.runLinesDropped = 0;
        if (selected == null) {
            return new StartResult.Refused(
                    StartRefusal.AGENT_MISSING,
                    java.util.List.of("a prompt needs an agent, and none is installed"),
                    false);
        }
        final String prompt = runPrompt();
        if (prompt == null) {
            return new StartResult.Refused(
                    StartRefusal.NO_PROMPT,
                    java.util.List.of(
                            "this task was started without a prompt, so there is nothing to run"),
                    false);
        }
        // Before anything of the run is written: a refused binary leaves no run behind.
        final AgentBinary.Pinned binary;
        switch (runner.agentBinary(container, selected.definition())) {
            case AgentBinary.Pinned pinned -> binary = pinned;
            case AgentBinary.Refused refused -> {
                return new StartResult.Refused(
                        StartRefusal.BINARY_REFUSED, java.util.List.of(refused.said()), false);
            }
        }
        final Path log = context.paths().tasks().containerState(container).resolve("task.log");
        // This run's log alone: a resumed task's last run must not answer for this one, nor stream
        // as if it were. A new empty file takes the last run's place in one rename, so a reader
        // never finds it missing, and a client paging the last run's log is told it is gone
        // rather than shown this run's lines at its positions. A link in its place is replaced,
        // never followed.
        try {
            RunLog.begin(log);
        } catch (java.io.IOException ex) {
            return new StartResult.Refused(
                    StartRefusal.RUN_NOT_BEGUN,
                    java.util.List.of(
                            "the run's log could not be emptied, so nothing was run: "
                                    + ex.getMessage()),
                    false);
        }
        // Continuing is what starting a task that has a session does - not a verb of its own - and
        // only where the agent says how to name one: nothing is guessed, and a fresh session says
        // it is one.
        final TaskSession sessions = new TaskSession(context);
        sessions.rememberFiles(container, selected.definition());
        final String continuing =
                sessions.toContinue(container, selected.definition()).orElse(null);
        final org.fuin.porelo.agent.api.RunRequest agentRequest =
                new org.fuin.porelo.agent.api.RunRequest(
                        prompt,
                        launchState.runModel,
                        launchState.request.maxTurns(),
                        continuing,
                        false,
                        true,
                        launchState.subagents);

        notices.notice(Notice.blank());
        notices.notice(
                Notice.said(
                        "running   "
                                + selected.name()
                                + " (up to "
                                + launchState.request.minutes()
                                + " minutes)"));
        notices.notice(
                Notice.said(
                        "session   "
                                + (continuing != null
                                        ? "continuing " + continuing
                                        : selected.definition().sessionIds() == null
                                                ? "a fresh one - this agent does not say how to continue one"
                                                : "a fresh one")));
        notices.flush();

        final java.util.function.Consumer<String> following = launchState.runLines;
        final Path state = context.paths().tasks().containerState(container);
        final String run = java.util.UUID.randomUUID().toString();
        try {
            RunLimit.recordMinutes(
                    java.util.List.of(state, context.paths().tasks().taskRecord(container)),
                    launchState.request.minutes());
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record this task's run limit: "
                            + ex.getMessage());
        }
        try {
            RunLimit.started(
                    state,
                    launchState.request.minutes(),
                    new RunLimit.Run(run, MachineBoot.current(), launchState.request.keep()));
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record this run's time limit: "
                            + ex.getMessage());
        }
        // Begun: its log is this run's and its limit open, so a start from now on finds it running.
        launchState.runBegun = true;
        launchState.runBegins.run();
        // A run answers for itself: the last run's declared end and its handed-back file are not
        // this run's, as a stopped task brought back clears them; a run refused before this point
        // leaves them.
        new TaskDone(context.paths()).clear(container);
        new TaskResult(context.paths()).clear(container);
        releaseReservation();
        final TaskRunRecords records = new TaskRunRecords(context);
        try {
            records.runStarted(container);
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not mark this task's work record: "
                            + ex.getMessage());
        }
        final ToolCalls calls = new ToolCalls(container, commandMask(container, environment));
        // Always followed, to read the run's tool calls as its lines arrive; shown only to a
        // caller that follows.
        final RunFollower follower =
                RunFollower.start(
                        log,
                        lines -> {
                            try {
                                calls.read(selected.toolEvents(lines), java.time.Instant.now());
                            } catch (RuntimeException ex) {
                                // The lines are still shown; the record says the agent could not
                                // say, never that no tool ran.
                                calls.read(java.util.Optional.empty(), java.time.Instant.now());
                            }
                            if (following == null) {
                                final java.util.List<@Nullable String> hidden =
                                        new java.util.ArrayList<>();
                                lines.forEach(line -> hidden.add(null));
                                return hidden;
                            }
                            return selected.format(lines);
                        },
                        following == null ? line -> {} : following,
                        context.limits().polling(java.time.Duration.ofMillis(250)),
                        context.limits().machines(RunFollower.LAST_WAIT));
        // Closed at the run's end however it ended, but where the agent may still run: a wait that
        // was interrupted, and a stop at the limit that did not go through; and where the machine
        // is going down, which ends the run as no run ends. Those are left to what ends or settles
        // a run nothing waits on.
        boolean settled = true;
        boolean unended = false;
        boolean answered = false;
        // Where the run failed without a code, its clean-up follows a failure.
        int ending = 1;
        try {
            int code;
            org.fuin.porelo.runtime.ContainerException killed = null;
            try {
                code =
                        runner.runAgent(
                                selected,
                                binary,
                                container,
                                agentRequest,
                                launchState.runEffort,
                                environment,
                                log,
                                java.time.Duration.ofMinutes(launchState.request.minutes()),
                                new org.fuin.porelo.runtime.Podman.Client(
                                        RunLimit.exitFile(state, run),
                                        process -> recordClient(state, run, process, notices)));
                launchState.leftOpen =
                        MachineBoot.endedByShutdown(
                                context.runner(), state, code, RunLimit.exitCode(state, run));
                unended = launchState.leftOpen;
                settled = !launchState.leftOpen;
            } catch (org.fuin.porelo.runtime.RunTimedOut ex) {
                killed = ex;
                code = TIMED_OUT;
                // A stop that went through closed the limit itself.
                settled = false;
                endAtLimit(context, container, launchState.request.minutes(), notices);
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                killed = ex;
                code = TIMED_OUT;
                // The agent goes on: what follows a run follows when it is settled.
                launchState.leftOpen = ex.getCause() instanceof InterruptedException;
                unended = launchState.leftOpen;
                settled = !unended;
            } finally {
                // Before anything else is written to the caller: while it runs, the follower is
                // the only one writing there.
                follower.close();
                if (following != null) {
                    launchState.runLinesDropped = follower.dropped();
                }
            }
            ending = code;
            try {
                if (RunLimit.superseded(state, run)) {
                    // The task was started again meanwhile: what is there is the later run's.
                    launchState.leftOpen = true;
                    unended = true;
                }
                if (!unended) {
                    records.runEnded(container, calls, code);
                }
            } catch (java.io.IOException ex) {
                // Left to what settles a run nothing waits on.
                settled = false;
                warn(
                        notices,
                        StartLines.PREFIX
                                + "could not complete this task's work record: "
                                + ex.getMessage());
            }
            if (killed != null) {
                // Whatever the agent managed to say before it was killed is the most useful thing
                // there is at this point. Throwing here would discard it, which is the opposite of
                // what someone diagnosing a stuck run needs.
                warn(notices, StartLines.PREFIX + String.valueOf(killed.getMessage()));
            }
            return new StartResult.Started(code);
        } finally {
            // Closed last: until then a process that takes over where this one ended settles it.
            try {
                final org.fuin.porelo.agent.api.Waiting waiting = selected.definition().waiting();
                launchState.runResult =
                        RunResult.of(
                                log,
                                waiting == null ? null : waiting.lastMessage(),
                                selected::format);
                if (!unended) {
                    keepOutcome(container, selected.definition(), notices);
                }
                answered = true;
            } finally {
                settleLimit(container, run, settled, ending, answered, notices);
            }
        }
    }

    private static void recordClient(
            Path state, String run, ProcessHandle client, StartNotices notices) {
        try {
            RunLimit.client(state, run, RunLimit.Waiter.of(client));
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX + "could not record this run's client: " + ex.getMessage());
        }
    }

    /** Keeps what a run that ended leaves: its session, and the file it hands back. */
    private void keepOutcome(
            String container,
            org.fuin.porelo.agent.api.AgentDefinition definition,
            StartNotices notices) {
        final Path log = context.paths().tasks().containerState(container).resolve("task.log");
        // Whatever the run named, even one that was killed: the transcript up to there is worth
        // going on from.
        final org.fuin.porelo.agent.api.SessionIds ids = definition.sessionIds();
        if (ids != null && definition.supportsResume()) {
            TaskSession.fromRun(log, ids)
                    .ifPresent(id -> new TaskSession(context).record(container, id));
        }
        takeResult(container, notices);
    }

    /**
     * Takes the file a run hands back. The run is the task's end as far as it goes: its file is
     * taken now, before whatever follows removes the container.
     */
    private void takeResult(String container, StartNotices notices) {
        try {
            new TaskResult(context.paths()).take(container);
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "the file this task hands back could not be kept: "
                            + ex.getMessage());
        }
    }

    /**
     * Asks an agent for its definition.
     *
     * @param agent Its name, or {@code null}.
     * @param err Where a failure is reported.
     * @return The definition, or {@code null}.
     */
    org.fuin.porelo.agent.api.@Nullable AgentDefinition definitionOf(
            @Nullable String agent, PrintWriter err) {
        if (agent != null) {
            try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
                return agents.find(agent).map(InstalledAgent::definition).orElse(null);
            } catch (RuntimeException ex) {
                warn(
                        new PrintedNotices(err, err),
                        StartLines.PREFIX
                                + "the run's session could not be read: "
                                + ex.getMessage());
            }
        }
        return null;
    }

    /**
     * Keeps what a run leaves whose waiter is gone, as the wait for it would have.
     *
     * @param container The task.
     * @param definition Its agent's, or {@code null}.
     * @param err Where a failure is reported.
     */
    void settledOutcome(
            String container,
            org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            PrintWriter err) {
        final StartNotices notices = new PrintedNotices(err, err);
        if (definition == null) {
            takeResult(container, notices);
        } else {
            keepOutcome(container, definition, notices);
        }
    }

    /**
     * Ends a run whose waiter is gone as {@link #promptEnded} ends one that was waited on.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param out Where the removal is said.
     * @param err Where what survived it is said.
     * @return Whether its clean-up went through, or none was to do.
     */
    boolean settledRunEnded(
            final String container, final int code, final PrintWriter out, final PrintWriter err) {
        // Its start handed it over long ago.
        launchState.handedOver = true;
        promptEnded(container, code, new PrintedNotices(out, err));
        return !launchState.cleanUpFailed;
    }

    /**
     * Runs the prompt in a task that existed already and is up again, with the agent it was made
     * with.
     *
     * <p><strong>Continuing is what starting a task with a prompt does</strong>, whether the task
     * is new or comes back: a start that brought a stopped task back and then ignored its prompt
     * reported a run nobody performed. The agent is the task's own, not whatever a caller names - a
     * conversation belongs to the agent that had it - and the run continues its session where the
     * agent can ({@link #runAgent}).
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentInExisting(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return runAgentInExisting(container, rendered, null, notices);
    }

    /**
     * Says whether a start of this task without a prompt runs its agent: the task is unattended, so
     * nobody is at a terminal to go in, and what waits in its inbox is what the agent is for.
     *
     * @param container The task's container.
     * @return Whether its profile records the unattended mode.
     */
    public boolean continuesFromInbox(final String container) {
        // After a reboot the runtime directory is gone until the resume puts it back: the saved
        // copy says the same of the task.
        final org.fuin.porelo.wire.TaskProfile profile = keptProfile(container);
        return profile != null && profile.mode() == org.fuin.porelo.wire.TaskMode.UNATTENDED;
    }

    /**
     * Runs the agent of a task that existed already with the one fixed line that tells it to read
     * its inbox and go on, continuing its session where the agent can.
     *
     * <p>Not the task's stored first prompt: that would do the task's work again.
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentFromInbox(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return runAgentInExisting(container, rendered, AgentWake.LINE, notices);
    }

    private @Nullable String runPrompt() {
        return launchState.request.prompt() != null
                ? launchState.request.prompt()
                : launchState.inboxPrompt;
    }

    private StartResult runAgentInExisting(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            @Nullable String prompt,
            StartNotices notices) {
        try {
            return runAgentInExistingSteps(container, rendered, prompt, notices);
        } finally {
            final String abandoned = launchState.uncleaned;
            launchState.uncleaned = null;
            if (abandoned != null) {
                // Failed before its clean-up, which is left to what settles a run.
                RunLimit.released(context.paths().tasks().containerState(container), abandoned);
            }
            // A run that never began, refused or failed before it, frees the task it held.
            releaseReservation();
        }
    }

    /**
     * Runs the agent of a task that exists, shows its run and ends it: a run that did not begin is
     * said as it is refused, before what its end cleans up says anything.
     */
    private StartResult runAgentInExistingSteps(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            @Nullable String prompt,
            StartNotices notices) {
        NoAgent.requireAgent(context, container);
        launchState.inboxPrompt = prompt;
        if (launchState.recordedLimit && prompt != null) {
            final @Nullable Integer recorded =
                    RunLimit.recordedMinutes(
                            java.util.List.of(
                                    context.paths().tasks().containerState(container),
                                    context.paths().tasks().taskRecord(container)));
            if (recorded != null) {
                launchState.request = launchState.request.toBuilder().minutes(recorded).build();
            }
        }
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
            final InstalledAgent selected =
                    profile == null || profile.agent() == null
                            ? null
                            : agents.find(profile.agent()).orElse(null);
            // Its number and its model as its start settled them: the run request is where an
            // unattended agent hears them, on every run, never from a file read again now.
            launchState.subagents = profile == null ? 0 : profile.subagents();
            launchState.runModel = profile == null ? null : profile.model();
            launchState.runEffort = profile == null ? null : profile.effort();
            // Checked against the agent as installed now, before anything runs in the container.
            final String gone =
                    selected == null
                            ? null
                            : TaskSession.effortGone(
                                    container, selected.definition(), launchState.runEffort);
            if (gone != null) {
                final StartResult refused =
                        new StartResult.Refused(
                                StartRefusal.EFFORT_GONE, java.util.List.of(gone), false);
                notices.ended(refused);
                return refused;
            }
            // Nothing extra for the exec: a container that exists already carries what it was
            // given.
            final StartResult ran =
                    runAgentOnly(
                            context.tasks(),
                            selected,
                            container,
                            java.util.Map.of(),
                            notices,
                            false);
            if (ran instanceof StartResult.Refused refused
                    && refused.reason() == StartRefusal.STARTS_HELD) {
                // The run never began: no earlier run's log is shown, and nothing is cleaned up.
                return ran;
            }
            if (rendered != null && selected != null) {
                rendered.accept(selected, container);
            }
            final int ended = promptEnded(container, ran.exitCode(), notices);
            if (!(ran instanceof StartResult.Started)) {
                return ran;
            }
            final StartResult back = new StartResult.BroughtBack(ended);
            notices.ended(back);
            return back;
        }
    }

    /**
     * Writes down what this task is, for anything that asks about it later.
     *
     * <p>Fails the run only when a session end was chosen: that choice is read back from here
     * alone, so a task that started without it would end otherwise than it was asked to. Otherwise
     * never: a task that cannot describe itself is worse than one that can, and far better than one
     * that did not start.
     *
     * <p>A task another task started records its parent.
     *
     * @param container Container name.
     * @param selected The agent, or {@code null} when the task has none.
     * @param branch Ref the work goes to, or {@code null}.
     * @param notices Where a failure to record is said.
     * @throws ProfileNotKept When a session end was chosen and cannot be recorded.
     */
    private void writeProfile(
            String container,
            @Nullable InstalledAgent selected,
            @Nullable String branch,
            StartNotices notices) {
        try {
            new org.fuin.porelo.wire.TaskProfile(
                            org.fuin.porelo.wire.TaskProfile.VERSION,
                            selected == null ? null : selected.definition().name(),
                            launchState.request.mode(),
                            launchState.request.prompt(),
                            branch,
                            java.time.Instant.now().toString(),
                            launchState.request.clearance(),
                            null,
                            launchState.servingName,
                            launchState.model.model(),
                            launchState.forgeBranch,
                            launchState.subagents,
                            launchState.request.parent(),
                            launchState.model.from(),
                            launchState.model.label().isEmpty() ? null : launchState.model.label(),
                            launchState.request.named(),
                            launchState.ownSettingsHash.isEmpty()
                                    ? null
                                    : launchState.ownSettingsHash,
                            launchState.callerKey,
                            launchState.request.effort(),
                            launchState.request.stopOnExit(),
                            launchState.request.endWithAgent())
                    .writeTo(context.paths().tasks().containerState(container));
        } catch (java.io.IOException ex) {
            if (launchState.request.stopOnExit()) {
                throw new ProfileNotKept(
                        "could not record what this task is ("
                                + ex.getMessage()
                                + "), so "
                                + (launchState.request.endWithAgent()
                                        ? "--end-with-agent"
                                        : "--stop-on-exit")
                                + " could not be kept; nothing was started");
            }
            warn(
                    notices,
                    StartLines.PREFIX + "could not record what this task is: " + ex.getMessage());
        }
    }

    /** A start whose chosen session end cannot be recorded, and so is no start. */
    static final class ProfileNotKept extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ProfileNotKept(final String message) {
            super(message);
        }
    }

    /**
     * Starts the task's work record and writes the event log's {@code started} event for a task
     * another task started, once it runs.
     *
     * @param container Container name.
     * @param projectName Its project.
     * @param selected The agent, or {@code null} when the task has none.
     * @param notices Where a failure to record is said.
     */
    private void recordStart(
            String container,
            String projectName,
            @Nullable InstalledAgent selected,
            StartNotices notices) {
        try {
            new TaskRunRecords(context)
                    .started(
                            container,
                            projectName,
                            launchState.workedOn == null ? null : launchState.workedOn.name(),
                            launchState.values,
                            selected == null ? null : selected.definition().name(),
                            launchState.model.model(),
                            launchState.model.from(),
                            launchState.request.effort(),
                            launchState.callerKey,
                            launchState.startParts.parts(),
                            launchState.recordedPlace);
        } catch (java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not start this task's work record: "
                            + ex.getMessage());
        }
        final String parent = launchState.request.parent();
        if (parent != null) {
            // Who started what, where a person reads the log: a task its parent stops is one the
            // log shows it started.
            EventLog.record(
                    context,
                    EventLog.STARTED,
                    projectName,
                    container,
                    "started by " + parent + " through its MCP endpoint");
        }
    }

    /**
     * Records a helper, so a resumed task can start the same thing rather than guess at it.
     *
     * @param name Helper name, matching its pid file.
     * @param command How it was started.
     * @param environment Extra variables it was given.
     * @param phase Whether it has to be up before the container, or needs the running container.
     */
    private void recordHelper(
            String name,
            java.util.List<String> command,
            java.util.Map<String, String> environment,
            String phase) {
        launchState.startedHelpers.add(
                new TaskHelpers.Helper(
                        name,
                        java.util.List.copyOf(command),
                        java.util.Map.copyOf(environment),
                        phase));
    }

    private Project project(PrintWriter out, PrintWriter err) {
        // A key this Porelo does not know is refused by the reader, with its line.
        return ProjectReader.read(launchState.request.projectFile());
    }

    /** Whether a start fetches before its task runs: a gated start of a project that connects. */
    private boolean fetches(
            final boolean gated,
            final Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        return gated
                && project.securityClass() != org.fuin.porelo.core.project.SecurityClass.OFFLINE
                && (repository.upstream() != null || launchState.request.upstream() != null);
    }

    /**
     * Builds the image layers for this run: the agent's, then the chosen image's.
     *
     * <p>The project's go last so they can rely on the agent already being installed - which is the
     * usual reason for having them at all.
     */
    private org.fuin.porelo.runtime.ImageLayers layers(
            org.fuin.porelo.agent.api.InstalledAgents agents,
            Project project,
            ImageChoice image,
            StartNotices notices) {

        org.fuin.porelo.runtime.ImageLayers layers = org.fuin.porelo.runtime.ImageLayers.none();

        final org.fuin.porelo.agent.api.InstalledAgent agent = select(agents);
        if (agent != null) {
            notices.notice(
                    Notice.said(
                            "agent     "
                                    + agent.name()
                                    + " "
                                    + (agent.definition().version() == null
                                            ? ""
                                            : agent.definition().version())));
            // The definition's own layers, so each artifact is fetched on its owner's side of the
            // user switch: a root one before the root steps, the agent's after it.
            final org.fuin.porelo.agent.api.ImageLayer own = agent.definition().imageLayer();
            layers = layers.and(own.asRoot(), own.asAgent());
            final NoticeWriter staging = NoticeWriter.of(notices, Notice.Stream.OUT);
            try {
                layers =
                        layers.and(
                                AgentStaging.stage(
                                        agent, project, context.paths(), context.runner(), staging),
                                java.util.List.of());
            } finally {
                staging.flush();
            }
            // Porelo's one commit hook, running the command the agent names for its trailers.
            layers =
                    layers.and(
                            org.fuin.porelo.runtime.CommitHook.layer(
                                    agent.definition().commitTrailerArguments()),
                            java.util.List.of());
            // Resolved after every layer, the project's too, as the start will find it.
            layers = layers.pinning(agent.definition().binary());
        }

        if (!project.imageSnippetLines().isEmpty()) {
            notices.notice(
                    Notice.said(
                            "snippet   "
                                    + project.imageSnippetLines().size()
                                    + " lines from "
                                    + (image.snippetFrom() == null
                                            ? "the image environment"
                                            : image.snippetFrom())));
            layers = layers.and(project.imageSnippetLines(), java.util.List.of());
        }
        return layers.recording(ImageRecording.of(project, image, agent));
    }

    /**
     * Settles how many subagents the task's agent may run at the same time: {@code --subagents},
     * else the project's {@code limits.subagents}, else none.
     *
     * @param project The project.
     * @param notices Where the number is said and a number below none is refused.
     * @return {@code false} when refused.
     */
    private boolean settleSubagents(Project project, StartNotices notices) {
        return !printed(subagentsSettled(project, notices), notices);
    }

    /**
     * Settles the number of subagents as {@link #settleSubagents} does, saying it.
     *
     * @param project The project.
     * @param notices Where the number is said.
     * @return Why a number below none is refused, or {@code null} once it is settled.
     */
    private StartResult.@Nullable Refused subagentsSettled(Project project, StartNotices notices) {
        final Integer flag = launchState.request.subagents();
        if (flag != null && flag < 0) {
            return new StartResult.Refused(
                    StartRefusal.WRONG_USE,
                    java.util.List.of("--subagents takes 0 or more, not " + flag),
                    true);
        }
        launchState.subagents = flag != null ? flag : project.limits().subagents();
        final String from = subagentsFrom(flag);
        launchState.subagentsAsked = from + " " + launchState.subagents;
        notices.notice(
                Notice.said(
                        "subagents      "
                                + (launchState.subagents == 0
                                        ? "none"
                                        : launchState.subagents + " at the same time")
                                + (launchState.subagents == 0 && from.equals("limits.subagents")
                                        ? ""
                                        : " (from " + from + ")")));
        return null;
    }

    /**
     * Says where a start's number of subagents comes from, as a refusal names it.
     *
     * @param flag Value of {@code --subagents}, or {@code null}.
     * @return The option or the key.
     */
    /**
     * Says why a start that reads found nothing it could read.
     *
     * @param readOnly Whether the start reads one repository only.
     * @param repository That repository.
     * @param project The project.
     * @return The line.
     */
    static String nothingToRead(
            final boolean readOnly, final String repository, final String project) {
        return (readOnly
                        ? "repository '" + repository + "' could not be read here"
                        : "no repository of '" + project + "' could be read here")
                + ", so this task would have nothing to"
                + " read; fix what is said above and start again";
    }

    /**
     * Whether a start's own agent must be able to certify its task before the workspace's
     * credential is held: on a host, for a task with a workspace, unless the start drew a key the
     * person certified ahead, which certifies the task itself.
     *
     * @param workspace Whether the start opened a workspace.
     * @param host Whether this machine is a host.
     * @param drawn Whether the start drew a key from a stock.
     * @return Whether the agent must certify.
     */
    static boolean agentMustCertify(
            final boolean workspace, final boolean host, final boolean drawn) {
        return workspace && host && !drawn;
    }

    static String subagentsFrom(@Nullable Integer flag) {
        return flag != null ? "--subagents" : "limits.subagents";
    }

    /**
     * Refuses a start with an effort its agent does not list, or with one and no agent.
     *
     * @param agent The task's agent, or {@code null}.
     * @param notices Where the refusal is said.
     * @return {@code true} when refused.
     */
    private boolean refusesEffort(@Nullable InstalledAgent agent, StartNotices notices) {
        return printedRefusal(effortRefusal(agent), notices);
    }

    /**
     * Says why a start's effort is refused for its agent, as {@link #effortRefused} says it.
     *
     * @param agent The task's agent, or {@code null}.
     * @return Why, or {@code null} when none was asked or the agent lists it.
     */
    private @Nullable String effortRefusal(@Nullable InstalledAgent agent) {
        return effortRefused(
                agent == null ? null : agent.definition(), launchState.request.effort());
    }

    /**
     * Prints a refusal of what was asked, for the parts of a start that still end on a boolean.
     *
     * @param detail Why, or {@code null} for none.
     * @param notices Where it is said.
     * @return Whether there was one.
     */
    private static boolean printedRefusal(
            final @Nullable String detail, final StartNotices notices) {
        if (detail == null) {
            return false;
        }
        return printed(
                new StartResult.Refused(StartRefusal.WRONG_USE, java.util.List.of(detail), true),
                notices);
    }

    /**
     * Says why an agent cannot be started with a reasoning effort, if it cannot, in the words every
     * interface refuses it with.
     *
     * @param definition The task's agent, or {@code null} for a task no agent runs in.
     * @param effort The effort asked for, or {@code null} for none.
     * @return The refusal, or {@code null} when none was asked or the agent lists it.
     */
    public static @Nullable String effortRefused(
            org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            @Nullable String effort) {
        if (effort == null) {
            return null;
        }
        if (definition == null) {
            return "no agent runs in this task, so the effort "
                    + effort
                    + " would change nothing; start it without --effort";
        }
        try {
            definition.effort().argumentsFor(definition.name(), effort);
            return null;
        } catch (org.fuin.porelo.agent.api.AgentException ex) {
            return String.valueOf(ex.getMessage())
                    + (definition.effort().values().isEmpty()
                            ? "; start it without --effort"
                            : "; start it with one of those, or without --effort");
        }
    }

    /**
     * Refuses a task whose agent cannot hold it to its number of subagents.
     *
     * @param agent The task's agent.
     * @param notices Where the refusal is said.
     * @return {@code true} when refused.
     */
    private boolean refusesSubagents(InstalledAgent agent, StartNotices notices) {
        return printedRefusal(subagentsRefusal(agent), notices);
    }

    /**
     * Says why a task's agent cannot hold it to its number of subagents, if it cannot.
     *
     * @param agent The task's agent.
     * @return Why, or {@code null} when its adapter can enforce the number.
     */
    private @Nullable String subagentsRefusal(InstalledAgent agent) {
        return subagentsRefused(
                agent.definition(), launchState.subagents, launchState.subagentsAsked);
    }

    /**
     * Says why an agent cannot be started for a number of subagents, if it cannot.
     *
     * @param definition The agent's definition.
     * @param subagents The most subagents the task allows at the same time.
     * @param asked Where the number came from, as the person wrote it.
     * @return Why not, or {@code null} when its adapter can enforce the number.
     */
    static @Nullable String subagentsRefused(
            org.fuin.porelo.agent.api.AgentDefinition definition, int subagents, String asked) {
        if (definition.subagents().enforces(subagents)) {
            return null;
        }
        return definition.name()
                + " can only switch its subagents off, so it can enforce 0 and not "
                + asked
                + "; start it with --subagents 0, or with an agent whose definition declares"
                + " 'subagents: count'";
    }

    @Nullable
    private InstalledAgent select(InstalledAgents agents) {
        // A start without an agent selects none, so nothing after builds, places, buys or brokers
        // one: every later step already takes no agent as a task with none.
        if (launchState.startParts.parts().noAgent()) {
            return null;
        }
        if (launchState.chosenAgent[0] != null) {
            return agents.require(launchState.chosenAgent[0]);
        }
        if (AgentChoice.wanted(launchState.request.agentName(), launchState.workedOn).name()
                != null) {
            if (launchState.decision == null) {
                launchState.decision =
                        AgentChoice.decided(
                                context,
                                agents,
                                launchState.request.agentName(),
                                launchState.workedOn);
            }
            return agentOf(agents, launchState.decision);
        }
        // Asked once per start: this is called at every step, and each asks every agent.
        if (launchState.decision == null) {
            launchState.decision =
                    AgentChoice.considerAgent(context, agents, null, launchState.workedOn);
        }
        if (launchState.decision.refusal() == null) {
            return agentOf(agents, launchState.decision);
        }
        // A person is asked to choose only when neither --agent, the repository nor what was found
        // named one.
        final String named =
                launchState.decision.refusal() != AgentChoice.AgentRefusal.SEVERAL_AGENTS
                                || launchState.offer == Offer.NOBODY
                        ? null
                        : agentName(
                                launchState.decision.found().stream()
                                        .map(AgentChoice.Found::agent)
                                        .toList(),
                                null,
                                launchState.offer,
                                launchState.chosenAgent);
        if (named == null) {
            throw new org.fuin.porelo.agent.api.AgentException(launchState.decision.detail());
        }
        return agents.require(named);
    }

    /**
     * Returns the chosen agent from the agents in hand: a step may hold another lookup's, each with
     * its own processes.
     */
    private static @Nullable InstalledAgent agentOf(
            final InstalledAgents agents, final AgentChoice.Choice choice) {
        return choice.agent() == null ? null : agents.require(choice.agent().name());
    }

    private void reportAgentChoice(final StartNotices notices) {
        if (launchState.agentChoiceReported || launchState.decision == null) {
            return;
        }
        sayFoundWarnings(launchState.decision, notices);
        if (launchState.chosenAgent[0] == null) {
            sayChoice(launchState.decision, notices);
        } else {
            final String picked = launchState.decision.picked(launchState.chosenAgent[0]);
            if (picked != null) {
                notices.notice(Notice.said(picked));
                notices.flush();
            }
        }
        launchState.agentChoiceReported = true;
    }

    private void sayChoice(final AgentChoice.Choice choice, final StartNotices notices) {
        final String line = choice.line(context.paths().xdg().home());
        if (line != null) {
            notices.notice(Notice.said(line));
            notices.flush();
        }
    }

    private static void sayFoundWarnings(
            final AgentChoice.Choice choice, final StartNotices notices) {
        for (final AgentChoice.Found found : choice.found()) {
            if (found.warning() != null) {
                warn(notices, StartLines.PREFIX + found.warning());
            }
        }
    }

    private AgentChoice.Found foundBy(final InstalledAgent agent) {
        final AgentChoice.Found decided =
                launchState.decision == null ? null : launchState.decision.foundBy(agent.name());
        return decided != null
                ? decided
                : launchState.foundLater.computeIfAbsent(
                        agent.name(), name -> AgentChoice.found(context, agent));
    }

    /**
     * The sign-in and the import that would give this agent its credential, the sign-in said first.
     * A provider that is a grant is signed in by none of them.
     */
    private AgentChoice.SignInWays signInWays(final @Nullable InstalledAgent agent) {
        if (agent == null) {
            return AgentChoice.SignInWays.of("", false, java.util.List.of());
        }
        final SelectedProvider selection = credentials().provider(agent);
        final var declared = agent.definition().provider();
        final boolean grant = selection != null && !selection.definition().grant().isEmpty();
        return AgentChoice.SignInWays.of(
                agent.name(),
                !grant && AgentLogin.signsInHere(context, agent.definition()),
                AgentChoice.importCommand(
                        foundBy(agent),
                        selection == null ? null : selection.name(),
                        declared == null ? null : declared.defaultProvider()));
    }

    /**
     * Returns the agent a start works with: the one named, else the one a person chooses when
     * several are installed, asked once and kept for the rest of the start.
     *
     * @param installed The installed agents' names.
     * @param named The one named, or {@code null}.
     * @param offer Who is asked.
     * @param chosen Where the choice is kept for this start.
     * @return The name, or {@code null} to leave it to the agent choice, which takes the only one
     *     or refuses.
     */
    static @Nullable String agentName(
            final java.util.List<String> installed,
            final @Nullable String named,
            final Offer offer,
            final @Nullable String[] chosen) {
        if (named != null) {
            return named;
        }
        if (chosen[0] == null && installed.size() > 1) {
            chosen[0] =
                    offer.choose(
                            "several agents are installed (" + String.join(", ", installed) + ")",
                            installed,
                            "porelo task start --agent <name>");
        }
        return chosen[0];
    }

    /**
     * Whether a mode is refused outright when the agent's credential cannot be had.
     *
     * <p>The two that asked for the agent itself. {@code SHELL} is not one of them: working inside
     * the container by hand is what it is for, and whether the agent could authenticate may not
     * matter to it at all - so it warns and starts, which is what every mode used to do.
     *
     * <p>Named rather than inlined because it is a decision, taken on 2026-09-12 after a locked
     * vault let an {@code AGENT} task build an image and a container and then land somebody in an
     * agent that could not authenticate.
     *
     * @param mode The mode asked for.
     * @return Whether a credential that cannot be had refuses the start.
     */
    static boolean refusesWithoutCredential(org.fuin.porelo.wire.TaskMode mode) {
        return mode == org.fuin.porelo.wire.TaskMode.UNATTENDED
                || mode == org.fuin.porelo.wire.TaskMode.AGENT;
    }

    /**
     * Builds the environment the container starts with.
     *
     * <p><strong>A phantom token, never the real credential.</strong> The agent inside the
     * container gets something that only Porelo's broker accepts, only for this task, and only
     * until it ends. An agent that leaks it has leaked something that stops working when the
     * container does.
     *
     * <p>Empty when the vault holds nothing for this agent - which is not an error. A task that
     * only needs a shell needs no credential, and failing here would make the common case depend on
     * the uncommon one.
     */
    /**
     * Returns the values a task was started with, as its record keeps them: a later run in the same
     * container is not given them again, and its command lines may hold them.
     *
     * @param paths Where the task's record is.
     * @param container The task.
     * @return The values; empty when the record holds none.
     */
    public static java.util.List<String> startValues(PoreloPaths paths, String container) {
        return TaskInventory.parametersGiven(paths.tasks().containerState(container))
                .values()
                .stream()
                .flatMap(given -> given.values().stream())
                .toList();
    }

    /**
     * Returns how this task's tool calls are masked: by every value of the vault this machine
     * holds, every value the run was given and every value the task was started with, which a later
     * run in the same container is not given again; a vault that cannot be read masks every command
     * line whole, since its values cannot be looked for.
     *
     * @param container The task.
     * @param environment What the run was given.
     * @return The mask.
     */
    private CommandMask commandMask(String container, java.util.Map<String, String> environment) {
        final org.fuin.porelo.vault.VaultFile vault = context.vault();
        final java.util.List<String> values = new java.util.ArrayList<>(environment.values());
        values.addAll(startValues(context.paths(), container));
        if (!vault.exists()) {
            return new CommandMask(values);
        }
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            return CommandMask.whole();
        }
        try {
            vault.read(opener.get()).values().forEach(entry -> values.add(entry.value()));
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return CommandMask.whole();
        }
        return new CommandMask(values);
    }

    private java.util.Map<String, String> environment(
            org.fuin.porelo.agent.api.InstalledAgents agents, StartNotices notices) {

        final org.fuin.porelo.agent.api.InstalledAgent agent = select(agents);
        if (agent == null) {
            return java.util.Map.of();
        }

        final String variable = credentials().tokenVariable(agent);
        if (variable == null) {
            return java.util.Map.of();
        }

        final java.util.Map<String, String> secrets = new java.util.LinkedHashMap<>();
        final var held = credentials().held(agent);
        if (held == null) {
            // Reported once already, where the proxy would have been started.
            return java.util.Map.of();
        }
        context.credentials().forEach((key, entry) -> secrets.put(key, entry.value()));
        secrets.put(held.record().vaultName(), held.view().value());
        final org.fuin.porelo.vault.TokenBroker broker =
                new org.fuin.porelo.vault.TokenBroker(() -> secrets);
        final org.fuin.porelo.vault.PhantomToken token =
                broker.mint(
                        held.record().vaultName(),
                        launchState.request.task(),
                        java.time.Duration.ofHours(launchState.request.tokenHours()));

        // The variable's name alone: a prefix is part of a secret.
        notices.notice(Notice.said("token     " + variable));
        return java.util.Map.of(variable, token.value());
    }

    /**
     * Writes whatever the agent needs before it will run in a container it has never seen.
     *
     * <p>A vendor's tool expects to have been used once already - a wizard answered, a folder
     * trusted, a credential where its own login would have put it. None of that exists in a fresh
     * container, so the tool stops and asks a person. The agent says what to write; this writes it,
     * understanding none of it.
     *
     * <p>A file in the workspace waits for its checkout, which refuses to overwrite a file its
     * repository tracks: placed before, it stopped the checkout, and the workspace was left without
     * the push that reaches the gate.
     *
     * @param runner Runs the container.
     * @param agent The selected agent, or {@code null}.
     * @param container Container name.
     * @param environment Variables already prepared for the task.
     * @param notices Where progress and problems are said.
     * @return The files in the workspace, still to be placed once it is checked out; {@code null}
     *     when the files could not be placed for an agent started attended, whose setup is the only
     *     place it hears its number of subagents, and the task must not start then.
     */
    private java.util.@org.jspecify.annotations.Nullable List<
                    org.fuin.porelo.agent.api.ContainerFile>
            placeAgentFiles(
                    TaskRunner runner,
                    org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent
                            agent,
                    String container,
                    java.util.Map<String, String> environment,
                    StartNotices notices) {

        if (agent == null) {
            return java.util.List.of();
        }
        final String variable = credentials().tokenVariable(agent);
        final String named = variable == null ? null : environment.get(variable);
        // An empty token rather than an early return. Two of the three files an agent declares
        // - onboarding done, this folder is trusted - have nothing to do with a credential, and
        // returning here withheld those too: somebody who starts a task without one and logs in
        // inside it met every dialog this requirement exists to remove. What to write without a
        // token is the agent's own decision, made against a blank one, not Porelo's to infer.
        final String token = named == null ? "" : named;
        try {
            final SelectedProvider selection = credentials().provider(agent);
            final var files =
                    agent.containerSetup(
                            new org.fuin.porelo.agent.api.SetupContext(
                                    token,
                                    credentials().credentialType(agent),
                                    TaskWorkspace.MOUNT,
                                    wiring().endpointFor(agent, environment),
                                    selection == null ? "" : selection.name(),
                                    launchState.subagents));
            final java.util.List<org.fuin.porelo.agent.api.ContainerFile> inWorkspace =
                    files.stream()
                            .filter(file -> file.path().startsWith(TaskWorkspace.MOUNT + "/"))
                            .toList();
            for (final var file : files) {
                if (!inWorkspace.contains(file)) {
                    runner.place(container, file);
                }
            }
            if (files.size() > inWorkspace.size()) {
                notices.notice(
                        Notice.said(
                                "prepared  "
                                        + (files.size() - inWorkspace.size())
                                        + " file(s) the agent needs to start"
                                        + " without being asked"));
            }
            return inWorkspace;
        } catch (java.io.IOException | RuntimeException ex) {
            return agentFilesFailed(agent, ex, notices) ? null : java.util.List.of();
        }
    }

    /**
     * Writes the settings files the project's build tools need, as their adapters answered them.
     *
     * @param runner Runs the container.
     * @param container Container name.
     * @param files What {@link ToolSettings} answered.
     * @param notices Where progress and problems are said.
     * @return {@code false} when they could not be placed: a build without them asks hosts the
     *     egress refuses, so the task must not start.
     */
    private boolean placeToolSettings(
            TaskRunner runner,
            String container,
            java.util.List<org.fuin.porelo.agent.api.ContainerFile> files,
            StartNotices notices) {
        if (files.isEmpty()) {
            return true;
        }
        try {
            for (final var file : files) {
                runner.place(container, file);
            }
        } catch (java.io.IOException | RuntimeException ex) {
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not place the build tools' settings: "
                            + ex.getMessage());
            return false;
        }
        notices.notice(
                Notice.said(
                        "prepared  "
                                + files.size()
                                + " settings file(s) for the build tools' repositories"));
        notices.flush();
        return true;
    }

    /**
     * Writes the agent's files in the workspace, once it is checked out.
     *
     * @param runner Runs the container.
     * @param agent The selected agent, or {@code null}.
     * @param container Container name.
     * @param files What {@link #placeAgentFiles} left for the workspace.
     * @param notices Where progress and problems are said.
     * @return {@code false} when they could not be placed and the task must not start, as {@link
     *     #placeAgentFiles} answers it.
     */
    private boolean placeWorkspaceFiles(
            TaskRunner runner,
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent,
            String container,
            java.util.List<org.fuin.porelo.agent.api.ContainerFile> files,
            StartNotices notices) {
        if (agent == null || files.isEmpty()) {
            return true;
        }
        if (launchState.request.reads()) {
            // Its workspace is mounted read only, so a copy into it fails and, attended, refused
            // the start; the agent asks what these would have answered, which is said once here.
            notices.notice(
                    Notice.said(
                            "skipped   "
                                    + files.size()
                                    + " file(s) the agent wants in "
                                    + TaskRepositories.MOUNT
                                    + ", which a task that reads its project cannot write; it may ask"
                                    + " what they answer"));
            notices.flush();
            return true;
        }
        try {
            for (final var file : files) {
                runner.place(container, file);
            }
            notices.notice(
                    Notice.said(
                            "prepared  "
                                    + files.size()
                                    + " file(s) in the workspace the agent needs to start"
                                    + " without being asked"));
            return true;
        } catch (java.io.IOException | RuntimeException ex) {
            return !agentFilesFailed(agent, ex, notices);
        }
    }

    /**
     * Says that the agent's files could not be placed.
     *
     * @param agent The selected agent.
     * @param ex What went wrong.
     * @param notices Where it is said.
     * @return Whether the task must not start: an agent started attended hears its number of
     *     subagents only from these files.
     */
    private boolean agentFilesFailed(
            org.fuin.porelo.agent.api.InstalledAgent agent, Exception ex, StartNotices notices) {
        notices.notice(
                Notice.warning(
                        StartLines.PREFIX
                                + "could not prepare the agent's files: "
                                + ex.getMessage()));
        if (launchState.request.mode() == org.fuin.porelo.wire.TaskMode.AGENT) {
            // Started attended, its agent has no run request: without its setup it would run
            // with its subagents as its own default has them, not as the task asks.
            warn(
                    notices,
                    StartLines.PREFIX
                            + agent.name()
                            + " is started attended and hears how many subagents it may run ("
                            + (launchState.subagents == 0
                                    ? "none"
                                    : launchState.subagents + " at the same time")
                            + ") only from these files, so the task is not started without"
                            + " them");
            return true;
        }
        // Otherwise not fatal: the run request carries the number, and the agent only asks the
        // questions this would have answered. Saying so beats a task that looks wired up and
        // then stops for input.
        notices.flush();
        return false;
    }

    /**
     * Makes sure podman will run Porelo's hooks, repairing what a command may repair.
     *
     * <p><strong>Two of the four states are just "write the files".</strong> A user who has never
     * run {@code porelo setup}, and one whose descriptors an upgrade left behind, were both told to
     * go and run a command - and being told to run a command is a thing people forget, which is how
     * a machine ends up with an installation nobody completed. Doing it here costs nothing and
     * removes the remembering.
     *
     * <p><strong>Why this is not the package's job.</strong> podman reads hook descriptors per
     * user, so an install script running as root does not know whose configuration to write, and
     * putting a {@code hooks_dir} in the system configuration would point every user's podman at
     * Porelo - which is the {@code SHADOWED} offence Porelo refuses to tolerate in other people's
     * drop-ins. Here it runs as the user, in their own configuration, because they asked for a
     * task.
     *
     * <p><strong>Why the other two still refuse.</strong> Missing binaries are a broken
     * installation and writing descriptors would not fix them; a drop-in of somebody else's that
     * sorts later is theirs, and Porelo does not get to delete or reorder it. And the repair is
     * verified rather than assumed: what podman will do is asked again afterwards, because
     * installing cannot rule either of those out.
     *
     * @param notices Where a repair and a refusal are said.
     * @return {@code true} if a task may start.
     */
    private boolean hooksReady(StartNotices notices) {
        return !printed(hooksRefusal(notices), notices);
    }

    /**
     * Makes sure podman will run Porelo's hooks, as {@link #hooksReady(StartNotices)} does, saying
     * a repair.
     *
     * @param notices Where a repair is said.
     * @return Why a task may not start, or {@code null} when it may.
     */
    private StartResult.@Nullable Refused hooksRefusal(final StartNotices notices) {

        final org.fuin.porelo.runtime.HookInstaller installer = context.hooks();
        org.fuin.porelo.runtime.HookInstaller.Registration hooks = installer.registration();

        if (hooks == org.fuin.porelo.runtime.HookInstaller.Registration.MISSING
                || hooks == org.fuin.porelo.runtime.HookInstaller.Registration.STALE) {
            final boolean first =
                    hooks == org.fuin.porelo.runtime.HookInstaller.Registration.MISSING;
            try {
                // Said out loud rather than done quietly: this writes into the operator's own
                // podman configuration, and somebody who removed the hooks on purpose should see
                // them come back rather than discover it later.
                final java.util.List<java.nio.file.Path> written = installer.install();
                notices.notice(
                        Notice.said(
                                "hooks     "
                                        + (first ? "registered with podman" : "brought up to date")
                                        + ", "
                                        + written.size()
                                        + " files"));
                notices.flush();
            } catch (java.io.IOException ex) {
                return new StartResult.Refused(
                        StartRefusal.MACHINE_UNSUPPORTED,
                        java.util.List.of(
                                "the hooks could not be registered with podman: "
                                        + ex.getMessage()
                                        + " - try 'porelo setup'"),
                        false);
            }
            hooks = installer.registration();
        }

        if (hooks == org.fuin.porelo.runtime.HookInstaller.Registration.ACTIVE) {
            return null;
        }

        // Without the hooks the container comes up with no firewall at all. Saying so is the only
        // safe outcome: starting it anyway is the failure Porelo exists to prevent. The binaries
        // being present is not enough - podman has to be told to run them, and a later drop-in can
        // point it somewhere else.
        return new StartResult.Refused(
                StartRefusal.MACHINE_UNSUPPORTED,
                java.util.List.of(
                        switch (hooks) {
                            case MISSING ->
                                    "the hooks are not registered with podman,"
                                            + " run 'porelo setup' first";
                            case DANGLING ->
                                    "the hook descriptors name binaries that are not"
                                            + " installed, run 'porelo setup' again";
                            case SHADOWED ->
                                    "another containers.conf.d drop-in points hooks_dir at "
                                            + installer.effectiveHooksDirectories()
                                            + ", so Porelo's hooks would not run";
                            // Names the files, because "run setup again" after an upgrade that
                            // changed nothing visible reads like superstition until you can see
                            // what differs.
                            case STALE ->
                                    "the installed hook files are from a different version of"
                                            + " Porelo, run 'porelo setup' again - "
                                            + installer.outdated();
                            case ACTIVE -> "";
                        }),
                false);
    }

    /**
     * Writes down what this run started, so the task can be resumed after it is stopped.
     *
     * @param container Container name.
     * @param err Where a failure is reported.
     */
    private java.util.Set<String> existingTasks(String container) {
        final java.util.Set<String> existing = new java.util.HashSet<>();
        existing.add(container);
        context.podman().poreloTasks().forEach(task -> existing.add(task.name()));
        return existing;
    }

    private void writeResumeRecord(String container, StartNotices notices) {
        if (launchState.startedHelpers.isEmpty()) {
            return;
        }
        try {
            new TaskHelpers(java.util.List.copyOf(launchState.startedHelpers))
                    .writeTo(context.paths().tasks().containerState(container));
        } catch (java.io.IOException ex) {
            // The task runs regardless; only resuming it later is lost.
            warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record how to resume this task: "
                            + ex.getMessage());
        }
    }

    /**
     * Says how to sign in, for an agent that has a sign-in of its own: the way out a person is told
     * first, because the other one - a shell - is where an agent with no credential says "Not
     * logged in".
     *
     * @param agent The agent, or {@code null}.
     * @return The sentence, ending in a space, or "".
     */
    private java.util.List<String> signInCommand(@Nullable InstalledAgent agent) {
        final AgentChoice.SignInWays ways = signInWays(agent);
        if (!ways.login().isEmpty()) {
            return ways.login();
        }
        if (!ways.importing().isEmpty()) {
            return ways.importing();
        }
        final SelectedProvider selection = agent == null ? null : credentials().provider(agent);
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                selection == null ? null : context.providers().get(selection.name());
        return nextCommand(
                agent == null ? null : agent.name(),
                agent != null && AgentLogin.signsInHere(context, agent.definition()),
                provider,
                agent == null ? "" : credentials().credentialLabel(agent));
    }

    private String signIn(@Nullable InstalledAgent agent) {
        final AgentChoice.SignInWays ways = signInWays(agent);
        if (!ways.none()) {
            final String said = ways.say();
            return Character.toUpperCase(said.charAt(0)) + said.substring(1) + "; ";
        }
        final SelectedProvider selection = agent == null ? null : credentials().provider(agent);
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                selection == null ? null : context.providers().get(selection.name());
        return nextStep(
                agent == null ? null : agent.name(),
                agent != null && AgentLogin.signsInHere(context, agent.definition()),
                provider,
                agent == null ? "" : credentials().credentialLabel(agent));
    }

    /**
     * Returns the one command that gets a task its credential, said where a start is refused for
     * want of it.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return The sentence, ending in "; ", or empty when there is nothing to name.
     */
    static String nextStep(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        final java.util.List<String> command = nextCommand(agent, logsIn, provider, credential);
        if (command.isEmpty()) {
            return "";
        }
        final String said = "'porelo " + String.join(" ", command) + "'";
        return switch (command.get(1)) {
            case "authorize" -> "Grant it first with " + said + "; ";
            case "login" -> "Sign in first with " + said + "; ";
            default -> "Store its key first with " + said + "; ";
        };
    }

    /**
     * Returns the one command that gets a task its credential, as {@link #nextStep} says it, as
     * arguments.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return Its arguments after {@code porelo}, or empty when there is nothing to name.
     */
    static java.util.List<String> nextCommand(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        if (provider != null && !provider.grant().isEmpty()) {
            return java.util.List.of("vault", "authorize", provider.name());
        }
        if (agent != null && logsIn) {
            return java.util.List.of("vault", "login", agent);
        }
        return credential.isEmpty()
                ? java.util.List.of()
                : java.util.List.of("vault", "put", credential);
    }

    /**
     * Returns the remedy for a credential a start lacks: the command a refusal would name, run on
     * this terminal - its own code, which asks a key without echo or runs the agent's sign-in - and
     * the credential looked for again after.
     *
     * @param unavailable What is missing, as the refusal says it.
     * @param command The command's arguments after {@code porelo}.
     * @param holds Whether the credential is there.
     * @return The remedy.
     */
    Offer.Remedy credentialRemedy(
            final String unavailable,
            final java.util.List<String> command,
            final java.util.function.BooleanSupplier holds) {
        final String said = "porelo " + String.join(" ", command);
        return new Offer.Remedy(
                unavailable,
                "Run '" + said + "' now?",
                said,
                "",
                false,
                () ->
                        context.exec()
                                        .applyAsInt(
                                                java.util.stream.Stream.concat(
                                                                java.util.stream.Stream.of(
                                                                        PoreloBinary.path()),
                                                                command.stream())
                                                        .toList())
                                == 0,
                holds);
    }

    private boolean refusesCredential(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent, StartNotices notices) {
        return printed(credentialRefusal(agent), notices);
    }

    /**
     * Says why the agent's credential cannot be brokered, and what to do about it.
     *
     * @param agent The task's agent, or {@code null}.
     * @return The refusal, or {@code null} when it can be.
     */
    private StartResult.@Nullable Refused credentialRefusal(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent) {
        final var refusal = credentials().unbrokerable(agent);
        if (refusal == null) {
            return null;
        }
        return new StartResult.Refused(
                StartRefusal.CREDENTIAL_REFUSED,
                java.util.List.of(refusal.reason(), refusal.remedy()),
                false);
    }

    /**
     * A refusal whose lines were said already, as notices: it names its reason and prints nothing
     * more.
     *
     * @param reason Why.
     * @return The refusal, with no lines of its own.
     */
    private static StartResult.Refused said(final StartRefusal reason) {
        return new StartResult.Refused(reason, java.util.List.of(), false);
    }

    /**
     * Prints a refusal, for the parts of a start that still end on a boolean.
     *
     * @param refused The refusal, or {@code null} for none.
     * @param notices Where its lines are said, each as a warning.
     * @return Whether there was one.
     */
    private static boolean printed(
            final StartResult.@Nullable Refused refused, final StartNotices notices) {
        if (refused == null) {
            return false;
        }
        warn(notices, StartLines.lines(refused).toArray(String[]::new));
        return true;
    }

    /** The provider the agent this start took was found signed in to; a flag still wins. */
    private @Nullable String foundProvider() {
        if (launchState.decision == null) {
            return null;
        }
        if (launchState.chosenAgent[0] == null) {
            return launchState.decision.provider();
        }
        final AgentChoice.Found chosen = launchState.decision.foundBy(launchState.chosenAgent[0]);
        return chosen == null ? null : chosen.provider();
    }

    /**
     * Checks a new start's credentials before the daemon asks an upstream for a host key, saying
     * what refuses it as notices.
     *
     * <p>The refusal's lines are said once, as the check finds it; the answer names the reason, and
     * the typed values the daemon reads ({@link #credentialRefusal()}, {@link
     * #credentialCheckCode()}) are filled from it in one place.
     *
     * @param notices Where progress and the refusal's lines go.
     * @return The refusal, with the reason, or empty when the credentials are ready or the start
     *     has none to check.
     */
    public java.util.Optional<StartResult.Refused> credentialsReady(final StartNotices notices) {
        launchState.credentialCheckCode = 69;
        launchState.credentialRefusal = null;
        if (launchState.request.dryRun()) {
            return java.util.Optional.empty();
        }
        // A project file or repository the start cannot settle is the launch's own refusal, in
        // its own order (a task name it would refuse first); the credential gate answers only for
        // credentials.
        final Project project;
        final org.fuin.porelo.core.project.Repository repository;
        try {
            project = ProjectReader.read(launchState.request.projectFile());
            repository = chosenRepository(project);
        } catch (ProjectException ex) {
            return java.util.Optional.empty();
        }
        launchState.workedOn = repository;
        final NoticeWriter out = NoticeWriter.of(notices, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(notices, Notice.Stream.ERR);
        try {
            final StartRefusal refusal =
                    credentialRefusal(
                            project,
                            launchState.request.projectFile(),
                            repository,
                            new LaunchReporter(notices, out, err));
            return java.util.Optional.ofNullable(refusal)
                    .map(reason -> new StartResult.Refused(reason, java.util.List.of(), false));
        } finally {
            out.flush();
            err.flush();
        }
    }

    /**
     * Returns the ordinary refusal's exit code when credential preflight did not raise a typed
     * error.
     */
    public int credentialCheckCode() {
        return launchState.credentialCheckCode;
    }

    /** A start refused before making anything because its model credential cannot be read. */
    public record CredentialRefusal(String agent, boolean locked, @Nullable String running) {}

    /** Uses the daemon's shared sign-in registry; a wait has the registry's own time limit. */
    public TaskLaunch waitingForSignIn(AgentSignInRuns runs, boolean wait) {
        launchState.signIns = runs;
        launchState.waitForSignIn = wait;
        return this;
    }

    /**
     * Returns the host's refusal of the start in its own words, or null when the host refused
     * nothing.
     */
    public @Nullable String hostRefusal() {
        return launchState.hostRefusal;
    }

    /** Returns the credential refusal, or null when the start was not refused for it. */
    public @Nullable CredentialRefusal credentialRefusal() {
        return launchState.credentialRefusal;
    }

    /** Refuses every missing non-model credential before considering a wait on the agent. */
    private boolean refusesOtherCredentials(
            Project project, org.fuin.porelo.wire.TaskMode mode, StartNotices notices) {
        return printed(otherCredentialsRefusal(project, mode), notices);
    }

    /**
     * Refuses every missing non-model credential before considering a wait on the agent.
     *
     * @param project The project the start reads.
     * @param mode How the task is to run.
     * @return The refusal, or {@code null} when none is missing.
     */
    private StartResult.@Nullable Refused otherCredentialsRefusal(
            Project project, org.fuin.porelo.wire.TaskMode mode) {
        // A destination nobody declared refuses a start in every mode, before whether its
        // credential is there: the same words and the same rule the launch and CanStart answer
        // with, so the earlier check cannot say it otherwise.
        final String undeclared =
                StartCheck.undeclared(
                        context,
                        launchState.request.projectFile(),
                        launchState.request.credentials());
        if (undeclared != null) {
            return new StartResult.Refused(
                    StartRefusal.CREDENTIAL_REFUSED,
                    java.util.List.of(
                            undeclared.substring(undeclared.indexOf('\n') + 1),
                            "nothing was created; declare it in "
                                    + context.paths().xdg().data().resolve("destinations")
                                    + ", or correct what names it"),
                    false);
        }
        if (mode != org.fuin.porelo.wire.TaskMode.UNATTENDED) {
            return null;
        }
        final java.util.Set<String> names =
                new java.util.LinkedHashSet<>(project.credentials().keySet());
        names.addAll(launchState.request.credentials().keySet());
        for (final String name : names) {
            final StartCredentials.State state =
                    CredentialWiring.credentialUnavailable(context.namedCredentials(), name);
            if (state == StartCredentials.State.PRESENT && authorizationMissing(name)) {
                // Asked of a person too, not only said here, in the launch's words: somebody else
                // may be the one who can grant it.
                AuthorizationsNeeded.raise(
                        context,
                        name,
                        startContainer(project),
                        project.name(),
                        AuthorizationsNeeded.NEVER);
                return new StartResult.Refused(
                        StartRefusal.CREDENTIAL_REFUSED,
                        java.util.List.of(
                                "credential '"
                                        + name
                                        + "': nobody has granted it yet; a person authorizes it once with"
                                        + " 'porelo vault authorize "
                                        + name
                                        + "'",
                                UNATTENDED_REFUSED),
                        false);
            }
            if (state != StartCredentials.State.PRESENT) {
                if (state == StartCredentials.State.VAULT_LOCKED) {
                    launchState.credentialRefusal = new CredentialRefusal("", true, null);
                }
                return new StartResult.Refused(
                        state == StartCredentials.State.VAULT_LOCKED
                                ? StartRefusal.VAULT_LOCKED
                                : StartRefusal.CREDENTIAL_REFUSED,
                        java.util.List.of(
                                "the project names credential '"
                                        + name
                                        + "', and "
                                        + CredentialWiring.reason(state, name),
                                UNATTENDED_REFUSED),
                        false);
            }
        }
        return null;
    }

    /** What a refusal of an unattended start for a credential says last. */
    private static final String UNATTENDED_REFUSED =
            "nothing was created; an unattended run cannot ask anybody, so it is refused rather than started to fail";

    /** Other missing credentials cannot be repaired by the agent's sign-in. */
    private boolean otherCredentialsPresent(Project project) {
        final java.util.Set<String> names =
                new java.util.LinkedHashSet<>(project.credentials().keySet());
        names.addAll(launchState.request.credentials().keySet());
        return names.stream()
                .allMatch(
                        name ->
                                CredentialWiring.credentialUnavailable(
                                                        context.namedCredentials(), name)
                                                == StartCredentials.State.PRESENT
                                        && !authorizationMissing(name));
    }

    /**
     * A stopped container keeps its agent; checking its recorded provider needs no installed
     * adapter.
     */
    private boolean refusesRecordedCredentials(
            org.fuin.porelo.wire.TaskProfile profile,
            String container,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            LaunchReporter reporter) {
        return printed(
                recordedCredentialsRefusal(profile, container, project, mode, reporter.err()),
                reporter.notices());
    }

    /**
     * Refuses a stopped task whose recorded agent's credential is missing, as {@link
     * #refusesRecordedCredentials} does.
     *
     * @param asking Where a shut vault asks to be opened.
     * @return The refusal, saying nothing where the daemon's sign-in registry answers it; or {@code
     *     null} when the task may start.
     */
    private StartResult.@Nullable Refused recordedCredentialsRefusal(
            org.fuin.porelo.wire.TaskProfile profile,
            String container,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            PrintWriter asking) {
        if (!refusesWithoutCredential(mode)) {
            return null;
        }
        final String agent = profile.agent();
        final String provider = profile.provider();
        context.openIfShut(
                provider != null
                        || !project.credentials().isEmpty()
                        || !launchState.request.credentials().isEmpty(),
                true,
                asking);
        final StartResult.Refused others = otherCredentialsRefusal(project, mode);
        if (others != null) {
            return others;
        }
        if (agent == null || provider == null) {
            return null;
        }
        // The broker's original key wins over a provider alias.
        final Path runtime = context.paths().tasks().containerState(container);
        final TaskHelpers helpers =
                TaskHelpers.readFrom(
                        java.nio.file.Files.isDirectory(runtime)
                                ? runtime
                                : context.paths().tasks().taskRecord(container));
        final String recordedKey = brokerCredential(helpers);
        final String[] unsaid = {null};
        final java.util.function.Supplier<StartCredentials.State> available =
                () -> {
                    unsaid[0] = null;
                    if (recordedKey != null) {
                        return CredentialWiring.credentialUnavailable(context, recordedKey);
                    }
                    final var stored = context.readableCredentials();
                    if (stored.isEmpty()) {
                        return StartCredentials.State.VAULT_LOCKED;
                    }
                    final var definition = context.providers().get(provider);
                    try {
                        return definition != null
                                        && new ProviderCredentials(context)
                                                .held(
                                                        definition,
                                                        launchState.request.credentialType(),
                                                        java.util.List.of())
                                                .isPresent()
                                ? StartCredentials.State.PRESENT
                                : StartCredentials.State.MISSING;
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        unsaid[0] = ex.getMessage();
                        return StartCredentials.State.MISSING;
                    }
                };
        final StartCredentials.Refusal refusal =
                StartCredentials.check(
                        agent,
                        available,
                        launchState.signIns,
                        launchState.waitForSignIn && otherCredentialsPresent(project));
        if (refusal == null) {
            return null;
        }
        launchState.credentialRefusal =
                new CredentialRefusal(
                        agent,
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (launchState.signIns != null) {
            // The daemon answers it with the sign-in it waits for, in words of its own.
            return new StartResult.Refused(credentialReason(), java.util.List.of(), false);
        }
        return new StartResult.Refused(
                credentialReason(),
                java.util.List.of(
                        String.valueOf(
                                CredentialWiring.reason(
                                        refusal.state(),
                                        recordedKey == null ? provider : recordedKey,
                                        unsaid[0])),
                        "nothing was created; "
                                + nextStep(
                                        agent,
                                        false,
                                        context.providers().get(provider),
                                        recordedKey == null ? provider : recordedKey)),
                false);
    }

    private static @Nullable String brokerCredential(TaskHelpers helpers) {
        for (final TaskHelpers.Helper helper : helpers.helpers()) {
            if ("vault".equals(helper.name())) {
                final int option = helper.command().indexOf("--credential");
                if (option >= 0 && option + 1 < helper.command().size()) {
                    return helper.command().get(option + 1);
                }
            }
        }
        return null;
    }

    /** Keeps terminal remedies and words on the same gate the daemon reads as values. */
    private boolean refusesStartCredentials(
            @Nullable InstalledAgent agent,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            LaunchReporter reporter) {
        return printed(
                startCredentialsRefusal(agent, project, mode, reporter.notices(), reporter.err()),
                reporter.notices());
    }

    /**
     * Keeps terminal remedies and words on the same gate the daemon reads as values, as {@link
     * #refusesStartCredentials} does.
     *
     * @param notices Where a credential put in place is said.
     * @param asking Where a shut vault asks to be opened and a remedy is offered.
     * @return The refusal, saying nothing where the daemon's sign-in registry answers it; or {@code
     *     null} when the task may start.
     */
    private StartResult.@Nullable Refused startCredentialsRefusal(
            @Nullable InstalledAgent agent,
            Project project,
            org.fuin.porelo.wire.TaskMode mode,
            StartNotices notices,
            PrintWriter asking) {
        if (!refusesWithoutCredential(mode)) {
            return null;
        }
        context.openIfShut(
                !project.credentials().isEmpty()
                        || !launchState.request.credentials().isEmpty()
                        || wiring().unavailableFor(agent) != StartCredentials.State.PRESENT,
                true,
                asking);
        final StartResult.Refused others = otherCredentialsRefusal(project, mode);
        if (others != null) {
            return others;
        }
        final StartResult.Refused unbrokerable = credentialRefusal(agent);
        if (unbrokerable != null) {
            return unbrokerable;
        }
        if (agent == null) {
            return null;
        }
        final StartCredentials.Refusal refusal =
                StartCredentials.check(
                        agent.name(),
                        () -> wiring().unavailableFor(agent),
                        launchState.signIns,
                        launchState.waitForSignIn && otherCredentialsPresent(project));
        if (refusal == null) {
            return null;
        }
        launchState.credentialRefusal =
                new CredentialRefusal(
                        agent.name(),
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (launchState.signIns != null) {
            // The daemon answers it with the sign-in it waits for, in words of its own.
            return new StartResult.Refused(credentialReason(), java.util.List.of(), false);
        }
        final String unavailable =
                java.util.Objects.requireNonNull(
                        CredentialWiring.reason(
                                refusal.state(),
                                credentials().credentialLabel(agent),
                                credentials().refusal()),
                        "a refused credential has a reason");
        final java.util.List<String> command =
                launchState.offer == Offer.NOBODY ? java.util.List.of() : signInCommand(agent);
        if (!command.isEmpty()
                && launchState.offer.resolve(
                        credentialRemedy(
                                unavailable,
                                command,
                                () ->
                                        wiring().unavailableFor(agent)
                                                == StartCredentials.State.PRESENT),
                        asking)) {
            launchState.credentialRefusal = null;
            notices.notice(
                    Notice.said(
                            "credential "
                                    + String.join(" ", command.subList(1, command.size()))
                                    + " - in place"));
            notices.flush();
            return null;
        }
        launchState.credentialRefusal =
                new CredentialRefusal(
                        agent.name(),
                        refusal.state() == StartCredentials.State.VAULT_LOCKED,
                        refusal.running());
        if (command.isEmpty()) {
            return new StartResult.Refused(
                    credentialReason(),
                    java.util.List.of(
                            unavailable,
                            "nothing was created; "
                                    + (mode == org.fuin.porelo.wire.TaskMode.UNATTENDED
                                            ? "an unattended run cannot ask anybody, so it is refused rather than started to fail. "
                                                    + signIn(agent).replaceFirst("; $", "")
                                            : "the agent would start without a credential and fail on its first request. "
                                                    + signIn(agent)
                                                    + "'--attach shell' starts the task without one.")),
                    false);
        }
        return new StartResult.Refused(credentialReason(), java.util.List.of(), true);
    }

    private CredentialChoice credentials() {
        if (credentials == null) {
            credentials =
                    new CredentialChoice(
                                    context,
                                    launchState.request.providerName() != null
                                            ? launchState.request.providerName()
                                            : foundProvider(),
                                    launchState.request.credentialType(),
                                    launchState.request.agentName())
                            .offering(launchState.offer);
        }
        return credentials;
    }

    /**
     * Tries to buy a token with a credential of the kind the broker buys with, once, before
     * anything exists.
     *
     * @param name The credential's vault entry.
     * @return Why it could not be bought, or {@code null} when it could or is not of that kind.
     */
    /** A declared grant is usable only after its authorization has been stored. */
    private boolean authorizationMissing(String name) {
        return ungrantedAuthorization(name) && !authorizationStored(name);
    }

    private boolean authorizationStored(String name) {
        return context.opener()
                .map(
                        opener ->
                                context.vault()
                                        .read(opener)
                                        .containsKey(TaskSecrets.GRANT_PREFIX + name))
                .orElse(false);
    }

    private boolean ungrantedAuthorization(String name) {
        final org.fuin.porelo.vault.VaultEntry entry =
                context.namedCredentials().map(stored -> stored.get(name)).orElse(null);
        return entry != null && org.fuin.porelo.supervisor.Grants.isGrant(entry.type());
    }

    private @Nullable String purchaseRefused(String name) {
        final org.fuin.porelo.vault.VaultEntry entry =
                context.namedCredentials().map(stored -> stored.get(name)).orElse(null);
        if (entry != null && org.fuin.porelo.supervisor.Grants.isGrant(entry.type())) {
            // Only whether a person has granted it: spending it here could rotate it under the
            // broker.
            final boolean granted = authorizationStored(name);
            return granted
                    ? null
                    : "nobody has granted it yet; a person authorizes it once with 'porelo vault authorize "
                            + name
                            + "'";
        }
        if (entry == null || !org.fuin.porelo.supervisor.TokenPurchase.KIND.equals(entry.type())) {
            return null;
        }
        try {
            new org.fuin.porelo.supervisor.TokenPurchase(
                            org.fuin.porelo.supervisor.TokenPurchase.Client.of(
                                    entry.value(), entry.settings()),
                            org.fuin.porelo.core.net.TrustedCertificates.builder(
                                            org.fuin.porelo.core.net.TrustedCertificates.file(
                                                    context.paths().xdg()))
                                    .connectTimeout(
                                            context.limits()
                                                    .services(java.time.Duration.ofSeconds(30)))
                                    .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                                    .build(),
                            java.time.Clock.systemUTC())
                    .current();
            return null;
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        } catch (org.fuin.porelo.supervisor.TokenPurchase.Refused ex) {
            return ex.getMessage();
        }
    }

    /** Returns the branch and source this task starts from, once settled. */
    public @Nullable TaskBase startingBranch() {
        return launchState.startingBranch;
    }

    /**
     * Fills the trailers the project asks of every commit from the task's values.
     *
     * @param project The project.
     * @param repository The repository the task works on.
     * @return The accepted values by trailer name; none for a task without a gate.
     * @throws ProjectException Naming a trailer whose filled value is no trailer value.
     */
    private java.util.Map<String, java.util.List<String>> filledTrailers(
            final Project project, final org.fuin.porelo.core.project.Repository repository) {
        if (launchState.request.noGate() || launchState.request.reads()) {
            return java.util.Map.of();
        }
        return project.commits()
                .filled(
                        project.parameters(),
                        launchState.values,
                        launchState.request.task(),
                        project.name(),
                        repository.name());
    }

    /**
     * Makes the task's branch at the forge from {@code --branch} or the repository's scheme, and
     * checks it is one the forge accepts and git can name.
     *
     * @param project The project.
     * @param repository The repository the task works on.
     * @return Why it is refused, or {@code null} once {@link #forgeBranch} holds it.
     */
    private @Nullable String settleForgeBranch(
            final Project project, final org.fuin.porelo.core.project.Repository repository) {
        final TaskBranch.Settled settled =
                TaskBranch.settle(
                        project,
                        repository.name(),
                        launchState.request.task(),
                        launchState.values,
                        launchState.request.branch());
        if (settled.refused() != null) {
            return settled.refused();
        }
        final String name = java.util.Objects.requireNonNull(settled.name());
        launchState.forgeBranch = name;
        return null;
    }

    /**
     * Says why the task's branch is another task's already: two tasks of one repository on one
     * branch would pass their work on onto one, and one would move the other's. Asked just before
     * the workspace opens, once the runtime is known to be there.
     *
     * @param project The project.
     * @return Why it is refused, or {@code null}.
     */
    private @Nullable String branchHeldElsewhere(final Project project) {
        if (launchState.forgeBranch == null || launchState.workedOn == null) {
            return null;
        }
        final String other =
                TaskBranch.heldBy(
                        context,
                        project.name(),
                        launchState.workedOn.name(),
                        launchState.forgeBranch,
                        startContainer(project));
        return other == null
                ? null
                : "the task's branch '"
                        + launchState.forgeBranch
                        + "' is "
                        + other
                        + "'s already, and two tasks would pass their work on onto one; name another"
                        + " with --branch or other values";
    }

    private CredentialWiring wiring() {
        if (wiring == null) {
            wiring =
                    new CredentialWiring(
                            context,
                            credentials(),
                            this::recordHelper,
                            launchState.request.task(),
                            launchState.request.tokenHours(),
                            launchState.request.upstream());
            wiring.owned = launchState.ownHelpers::add;
        }
        return wiring;
    }

    private GateWiring gate() {
        if (gate == null) {
            gate =
                    new GateWiring(
                            context,
                            this::recordHelper,
                            launchState.request.projectFile(),
                            launchState.request.upstream(),
                            launchState.request.repository());
        }
        return gate;
    }

    /**
     * Returns the branch an online start found the upstream holding already, when the start was
     * refused for it.
     *
     * @return The branch and why, or {@code null}.
     */
    public @Nullable BranchTaken branchTaken() {
        if (launchState.heldElsewhere != null) {
            return launchState.heldElsewhere;
        }
        if (workspace == null || workspace.takenBranch() == null) {
            return null;
        }
        return new BranchTaken(
                launchState.request.task(),
                java.util.Objects.requireNonNull(workspace.takenBranch()),
                String.valueOf(workspace.refusal()));
    }

    /**
     * The branch a start found taken - at the upstream, or by another task here - and why it was
     * refused.
     *
     * @param task The task's name, as the start settled it.
     * @param branch The branch.
     * @param detail What the refusal said.
     */
    public record BranchTaken(String task, String branch, String detail) {}

    /**
     * Returns the earlier work of this task's name that waits at the gate, when the start was
     * refused for it.
     *
     * @return The work, or {@code null}.
     */
    public org.fuin.porelo.gate.GitGate.@Nullable Waiting earlierWork() {
        return workspace == null ? null : workspace.earlierWork();
    }

    private WorkspaceSetup workspace() {
        if (workspace == null) {
            workspace =
                    new WorkspaceSetup(
                            context,
                            launchState.request.task(),
                            launchState.request.upstream(),
                            launchState.request.repository());
        }
        return workspace;
    }

    /**
     * Returns the repository this task works on, refusing a request that names none.
     *
     * <p><strong>There is no case where Porelo picks</strong>, not even when the project has
     * exactly one. A default would be paid for later and somewhere else: a project that grows a
     * second repository would silently change what an existing command does, and a command whose
     * meaning depends on how many repositories exist today is one nobody can read. Naming it is one
     * word.
     *
     * <p>A task with no gate is the exception, and not really one: it gets an empty directory and
     * cannot commit anywhere, so there is no repository for it to be about.
     *
     * @param project The project.
     * @return The repository.
     * @throws ProjectException When none was named, or none of that name exists. The message names
     *     what there is to choose from.
     */
    private org.fuin.porelo.core.project.Repository chosenRepository(Project project) {
        if (launchState.request.repository() == null
                || launchState.request.repository().isBlank()) {
            // A task that reads them all takes its agent, image and egress from the project's own,
            // as one without a gate does: it works in none of them.
            if (launchState.request.noGate()
                    || launchState.request.allRepositories()
                    || launchState.request.dryRun()) {
                // A dry run starts nothing, so there is no task to start on a guessed repository -
                // which is the only thing the refusal below protects. What it reports without one
                // is the project's own repository, and that is not a pick: its egress and limits
                // ARE the project's block, so the answer is the project-level plan, true of every
                // repository. A repository of its own adds to it, which is why naming one shows
                // more rather than something else.
                return project.ownRepository();
            }
            // Ready to paste, because the first run of all is the one that cannot know the answer:
            // the wizard writes the project file moments earlier, and being told what there is to
            // choose from without being told how to say it would make the improvement into an
            // obstacle.
            throw new ProjectException(
                    "say which repository this task is for."
                            + System.lineSeparator()
                            + "       '"
                            + project.name()
                            + "' works in: "
                            + String.join(", ", project.workRepositoryNames())
                            // No task name in it: an unnamed task is named after the repository it
                            // gets, and the placeholder it carries until then is nothing a person
                            // chose.
                            + System.lineSeparator()
                            + "       porelo task start --repository "
                            + project.workRepositoryNames().get(0));
        }
        final org.fuin.porelo.core.project.Repository chosen =
                GateSupport.repository(project, launchState.request.repository());
        if (OwnRepository.refused(project, chosen.name())) {
            throw new ProjectException(OwnRepository.refusal(project));
        }
        final String offHost =
                new HostForgeAddress(context)
                        .refusal(project, chosen.name(), launchState.request.upstream());
        if (offHost != null) {
            throw new ProjectException(offHost);
        }
        return chosen;
    }

    private ClearanceWiring clearance() {
        if (clearanceWiring == null) {
            clearanceWiring =
                    new ClearanceWiring(
                            context,
                            this::recordHelper,
                            launchState.request.task(),
                            launchState.request.clearance());
        }
        return clearanceWiring;
    }

    /**
     * Which credential this task uses, and what to say about it. Built on first use because it
     * reads the options, and those are not set until picocli has parsed them.
     */
    private @Nullable CredentialChoice credentials;

    /** The broker, the relay and the signing agent this task needs. Built on first use. */
    private @Nullable CredentialWiring wiring;

    /** How the git gate is bound and firewalled for this task. Built on first use. */
    private @Nullable GateWiring gate;

    /** The repository the agent works in. Built on first use. */
    private @Nullable WorkspaceSetup workspace;

    /** The watcher that asks about blocked connections. Built on first use. */
    private @Nullable ClearanceWiring clearanceWiring;

    /**
     * Writes a certified task's certifiers beside its state, where its gate and a resume find them,
     * and names them for the gate.
     */
    private GateWiring.Certified certifiedGate(
            String container, TaskCertification.Issued issued, String hostRepository)
            throws java.io.IOException {
        final java.nio.file.Path file =
                context.paths().tasks().containerState(container).resolve(TaskState.CERTIFIERS);
        java.nio.file.Files.writeString(file, issued.signers());
        TaskState.certifiedUntil(
                context.paths().tasks().containerState(container),
                issued.certificate().validBefore());
        return new GateWiring.Certified(
                issued.principal(),
                file,
                // The host's own forge names a project's organization after the project.
                host.present() ? hostRepository : null);
    }

    /** The agent of the person starting the task, or {@code null} when there is none. */
    private static java.nio.file.@org.jspecify.annotations.Nullable Path agentSocket() {
        final String socket = System.getenv("SSH_AUTH_SOCK");
        return socket == null || socket.isBlank() ? null : java.nio.file.Path.of(socket);
    }

    /**
     * Removes a task that finished, and holds one that failed.
     *
     * <p><strong>A failure is kept, because nobody can ask for that in advance.</strong> {@code
     * --keep} has to be decided before the run, and the run an operator wants to look at is the one
     * that went wrong - which is known only afterwards. So a non-zero exit stops the container
     * rather than removing it: the workspace, the logs and anything that never reached the gate
     * stay where they are, {@code task attach} offers to bring it back, and discarding it is a
     * separate decision made by name.
     *
     * <p>Stopped through {@link TaskControl}, not by leaving it running: a task nobody is watching
     * that still holds a firewall, a gate and a credential proxy is not "kept", it is abandoned.
     * That is also what writes down what the workspace held.
     *
     * @param runner Runs the container.
     * @param container Container name.
     * @param code Exit code of the run.
     * @param notices Where the decision is said, and what survived.
     * @return The run's failure, or 70 if cleanup of a successful run failed.
     */
    private int cleanUp(TaskRunner runner, String container, int code, StartNotices notices) {
        return cleanUp(runner, container, code, launchState.request.keep(), notices);
    }

    /**
     * Removes a task that finished, and holds one that failed, as {@link #cleanUp(TaskRunner,
     * String, int, StartNotices)} does.
     *
     * @param runner Runs the container.
     * @param container Container name.
     * @param code Exit code of the run.
     * @param keep Whether the container is left as it is; a start that failed never is.
     * @param notices Where the decision is said, and what survived.
     * @return The run's failure, or 70 if cleanup of a successful run failed.
     */
    private int cleanUp(
            TaskRunner runner, String container, int code, boolean keep, StartNotices notices) {
        try {
            return cleanUpOrFail(runner, container, code, keep, notices);
        } catch (final RuntimeException ex) {
            // Said, never in its place: what failed while cleaning up replaced the refusal that
            // caused the clean-up, and a start refused for its agent answered over the socket that
            // its container was no task Porelo made.
            launchState.cleanUpFailed = true;
            warn(notices, StartLines.PREFIX + "cleaning up after it failed: " + ex.getMessage());
            return failedIfZero(code);
        }
    }

    /** The code a run that succeeded ends with when its clean-up failed. */
    private static final int CLEAN_UP_FAILED_CODE = 70;

    /**
     * The code a run ends with once its clean-up did not go through: its own failure, or, for a run
     * that succeeded, that the clean-up failed.
     */
    private static int failedIfZero(final int code) {
        return code == 0 ? CLEAN_UP_FAILED_CODE : code;
    }

    /**
     * Returns where a host's forge keeps the copy an online task's push goes to: the repository
     * part of its placed address, {@code <project>/<central's last part>}, as the host's follow
     * made it, never the row's name.
     *
     * @param project The project, as the host placed it.
     * @param repository The task's repository.
     * @return {@code <project>/<repo>}.
     */
    public static String hostPushRepository(
            Project project, org.fuin.porelo.core.project.Repository repository) {
        // Before a certified gate is made the start refused a row without a central on a host.
        final String copy =
                HostForgeAddress.copyOf(
                        project.name(),
                        repository.central() != null
                                ? repository.central()
                                : repository.upstream());
        return copy != null ? copy : project.name() + "/" + repository.name();
    }

    /**
     * Ends what a start made for a task once no container of it runs: its helpers, by their pid
     * files, and its MCP endpoint.
     *
     * <p>Only when no container is running: a start that failed fires no poststop hook, and the
     * helpers of one that runs belong to it.
     *
     * @param context Where the task's state and podman come from.
     * @param container The task.
     */
    public static void reapOrphans(PoreloContext context, String container) {
        // A task whose removal took its record runs nothing of Porelo's, and podman is asked about
        // a task by its recorded id alone: asking by the name refuses it as no task Porelo made.
        if (context.recordedId(container) != null
                && context.podman().pidOf(container).orElse(0L) > 0) {
            return;
        }
        TaskLifecycle.stopHelpers(context.paths().tasks().containerState(container));
        // Its porelo-mcp went with the helpers; the daemon socket opened for it lives in porelod,
        // which no pid file reaches. Before the state goes: the stop finds porelo-mcp by its file.
        McpWiring.stop(context, container);
    }

    /**
     * Notes that a task stopped before it was handed on holds nothing, where its stop could not
     * say: before its workspace is a checkout nothing can be asked, and the removal its start names
     * then refused without {@code --force} a task nobody had worked in.
     *
     * @param container The task.
     */
    private void heldNothing(String container) {
        final UnhandedWork.Held nothing = new UnhandedWork.Held(true, 0, 0, null);
        for (final java.nio.file.Path where :
                java.util.List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            if (!UnhandedWork.read(where).readable()) {
                UnhandedWork.note(where, nothing);
            }
        }
    }

    /** Says what a clean-up's stop left running, and keeps that it did not go through. */
    private boolean cleanedBy(TaskControl.Stopped stopped, StartNotices notices) {
        final boolean clean = reportStop(stopped, notices);
        launchState.cleanUpFailed |= !clean;
        return clean;
    }

    private static boolean reportStop(TaskControl.Stopped stopped, StartNotices notices) {
        for (final String alive : stopped.surviving()) {
            notices.notice(Notice.warning(StartLines.PREFIX + "still running: " + alive));
        }
        notices.flush();
        return stopped.clean();
    }

    /**
     * Ends what a start made for a container podman never made: its place in the project's
     * conversations, its mailbox, its guide and its state, as {@code task remove} ends them for a
     * task. Without a recorded container, no removal reached them, and the account stayed at the
     * transport until a prune forgot the only secret that could retire it.
     *
     * @param container Container name.
     * @param notices Where what could not be ended is said.
     */
    private void forgetUnmade(String container, StartNotices notices) {
        final Project enrolled = launchState.enrolledIn;
        if (enrolled == null) {
            // Refused before it joined anything: nothing of it was made.
            launchState.forgotten = true;
            return;
        }
        final NoticeWriter retiring = NoticeWriter.of(notices, Notice.Stream.ERR);
        boolean all =
                !launchState.enrolledInConversations
                        || new TaskConversations(context).retire(enrolled, container, retiring);
        retiring.flush();
        try {
            new Mailbox(context.paths().messaging().mailbox(container)).delete(context.limits());
            new TaskGuide(context.paths(), container).delete();
            new TaskResult(context.paths()).forget(container);
            new TaskGiven(context.paths()).forget(container);
        } catch (java.io.IOException ex) {
            all = false;
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "could not delete the mailbox of "
                                    + container
                                    + ": "
                                    + ex));
        }
        try {
            new TaskRepositories(context.paths(), container).delete();
        } catch (java.io.IOException ex) {
            all = false;
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "could not delete what "
                                    + container
                                    + " was to read: "
                                    + ex));
        }
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        if (java.nio.file.Files.isDirectory(state)) {
            try (java.util.stream.Stream<java.nio.file.Path> paths =
                    java.nio.file.Files.walk(state)) {
                for (final java.nio.file.Path path :
                        paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    java.nio.file.Files.deleteIfExists(path);
                }
            } catch (java.io.IOException ex) {
                all = false;
                notices.notice(
                        Notice.warning(
                                StartLines.PREFIX
                                        + "could not delete the state of "
                                        + container
                                        + ": "
                                        + ex));
            }
        }
        notices.flush();
        // Everything it made is gone again: its claim would only hold the name and the vault.
        launchState.forgotten = all;
    }

    /** Whether the task reads its whole project: asked for now, or made so. */
    private boolean reads(final String container) {
        return launchState.request.reads()
                || new TaskRepositories(context.paths(), container).exists();
    }

    /**
     * Ends a run with a prompt: a task that reads its project is stopped and kept at its run's end,
     * any other removed, as at a terminal.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param notices Where the removal is said, and what survived it.
     * @return The run's code, or 70 when a run that succeeded could not be removed.
     */
    public int promptEnded(final String container, final int code, final StartNotices notices) {
        final String run = launchState.uncleaned;
        launchState.uncleaned = null;
        launchState.cleanUpFailed = false;
        if (launchState.leftOpen || !reads(container)) {
            return code;
        }
        final Path state = context.paths().tasks().containerState(container);
        try {
            if (run == null) {
                return cleanUp(
                        context.tasks(), container, code, launchState.request.keep(), notices);
            }
            // Under the task's lock, as a start takes it: never a later run's task.
            return new TaskReservations(context)
                    .mutate(
                            container,
                            () -> {
                                final RunLimit.CleanUp due = RunLimit.cleanUp(state);
                                if (due == null || !due.run().run().id().equals(run)) {
                                    return code;
                                }
                                final int ended =
                                        cleanUp(
                                                context.tasks(),
                                                container,
                                                code,
                                                launchState.request.keep(),
                                                notices);
                                if (!launchState.cleanUpFailed) {
                                    RunLimit.cleanedUp(state, run);
                                }
                                return ended;
                            });
        } catch (final TaskReservations.ContainerNameTaken ex) {
            // A start has it: its task is in use again.
            return code;
        } catch (final java.io.IOException ex) {
            warn(
                    notices,
                    StartLines.PREFIX + "could not record this run's clean-up: " + ex.getMessage());
            return code;
        } finally {
            if (run != null) {
                // One that did not go through is tried again by what settles a run.
                RunLimit.released(state, run);
            }
        }
    }

    private int cleanUpOrFail(
            TaskRunner runner, String container, int code, boolean keep, StartNotices notices) {
        final boolean failedOwn = launchState.launching && !launchState.handedOver && code != 0;
        if (!failedOwn) {
            return cleanUpRecorded(runner, container, code, keep, notices);
        }
        final String onDisk = context.recordedId(container);
        final String made = launchState.createdId;
        if (made != null && !made.equals(onDisk)) {
            return removeUnrecorded(container, made, onDisk == null, code, notices);
        }
        // The helpers it leaves, taken before its stop reaps them by their pid files and forgets
        // those: a stop only asks, and a broker that came up and ignores SIGTERM outlived the
        // start that failed after it. The state's only when the name's record is this start's.
        final java.util.Set<ProcessHandle> helpers =
                new java.util.LinkedHashSet<>(launchState.ownHelpers);
        if (made != null || onDisk == null) {
            helpers.addAll(
                    TaskLifecycle.running(context.paths().tasks().containerState(container)));
        }
        try {
            return cleanUpRecorded(runner, container, code, keep, notices);
        } finally {
            if (!org.fuin.porelo.wire.HelperPid.endAll(
                    helpers,
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits())) {
                warn(notices, StartLines.PREFIX + "still running: a helper of " + container);
            }
        }
    }

    /**
     * Removes the container a failed start made when the name's record does not name it: the first
     * id record failed after the create. Every stop of a task resolves it from that record, and
     * refused this one, so the container stayed, recorded nowhere, and the broker the start had
     * started ran on. Removed by the id its create gave back, and its helpers ended by the handles
     * it holds, and by its pid files when no record names another start.
     *
     * @param container The task.
     * @param made The id its create gave back.
     * @param unrecorded Whether no record names any container for the name.
     * @param code The start's failure.
     * @param notices Where what survived is said.
     * @return The start's failure.
     */
    private int removeUnrecorded(
            final String container,
            final String made,
            final boolean unrecorded,
            final int code,
            final StartNotices notices) {
        final boolean ended =
                unrecorded
                        ? TaskLifecycle.endHelpers(
                                context.paths().tasks().containerState(container),
                                launchState.ownHelpers,
                                context.limits().machines(GateWiring.HELPER_GRACE),
                                context.limits())
                        : org.fuin.porelo.wire.HelperPid.endAll(
                                launchState.ownHelpers,
                                context.limits().machines(GateWiring.HELPER_GRACE),
                                context.limits());
        context.podman().remove(made);
        if (context.podman().stateOf(made)
                != org.fuin.porelo.runtime.Podman.ContainerState.ABSENT) {
            notices.notice(
                    Notice.warning(
                            StartLines.PREFIX
                                    + "still running: container "
                                    + container
                                    + " ("
                                    + made
                                    + ")"));
        }
        if (!ended) {
            notices.notice(
                    Notice.warning(StartLines.PREFIX + "still running: a helper of " + container));
        }
        notices.flush();
        if (unrecorded) {
            McpWiring.stop(context, container);
            // Made and gone again: what the start made for it goes as for one podman never made.
            forgetUnmade(container, notices);
        }
        return code;
    }

    private int cleanUpRecorded(
            TaskRunner runner, String container, int code, boolean keep, StartNotices notices) {

        // Only the container it recorded is the start's: one of the same name it never made is
        // somebody else's, and stopping or removing it by name destroyed what was not Porelo's. A
        // start that failed trusts only the id its own create gave back: the record on disk is the
        // name's, and a start of the same name racing this one wrote its own there.
        final boolean ownStart = launchState.launching && !launchState.handedOver;
        final String onDisk = context.recordedId(container);
        final String recorded = ownStart ? launchState.createdId : onDisk;
        if (ownStart && recorded == null && onDisk != null) {
            // A record of a container podman no longer knows names nothing: left, it named a task
            // that was gone. One of a live container is another start's and stays.
            try {
                new TaskReservations(context).forgetGone(container, onDisk);
            } catch (java.io.IOException | org.fuin.porelo.core.process.CommandException ex) {
                warn(
                        notices,
                        StartLines.PREFIX
                                + "could not forget the record of "
                                + container
                                + ": "
                                + ex);
            }
        }
        if (ownStart
                && recorded == null
                && onDisk != null
                && context.podman().stateOf(onDisk)
                        != org.fuin.porelo.runtime.Podman.ContainerState.ABSENT) {
            // Another start's task holds the name: nothing of it is this start's to stop or
            // forget, its helpers and its state least of all. What this start made before its
            // create is still its own, a broker first: ended by the handles it holds, since the
            // pid files in the name's directory may name the other start's helpers by now.
            for (final ProcessHandle helper : launchState.ownHelpers) {
                org.fuin.porelo.wire.HelperPid.end(
                        helper,
                        context.limits().machines(GateWiring.HELPER_GRACE),
                        context.limits());
            }
            return code;
        }
        final boolean exists =
                recorded != null
                        && context.podman().stateOf(recorded)
                                != org.fuin.porelo.runtime.Podman.ContainerState.ABSENT;
        boolean unmade = false;
        // A task that read its whole project wrote nothing anybody can take back, so its end asks
        // nothing about work. It is kept as any task is, for its Result: removed at its end, a
        // discussion's idea went with it. Asked of the task too: one brought back by its name
        // alone was made to read all the same.
        final boolean reading = reads(container);
        final boolean kept = keep;
        // A run its limit ended is kept as a failed one is, with its log, whatever it read: its
        // removal took the log that says why it never ended. By its code and its record both: a
        // record a later session never cleared is no end of that session.
        final boolean limited =
                code == TIMED_OUT
                        && RunLimit.endedBy(context.paths().tasks().containerState(container))
                                != null;

        if (code != 0 && exists && launchState.discarding && !launchState.handedOver) {
            // Refused before anybody worked in it, and before it was recorded as one to bring
            // back: kept, the next start resumed it without what it was refused for.
            heldNothing(container);
            final TaskControl.Stopped removed =
                    new TaskControl(context).remove(container, false, true);
            if (!cleanedBy(removed, notices)) return code;
            notices.notice(
                    Notice.said(
                            "removed   "
                                    + container
                                    + " - it was refused before it was handed on"));
            notices.flush();
        } else if (code != 0 && exists && !kept && (!reading || limited)) {
            if (!launchState.handedOver) {
                // Kept to be started again, which brings back what is recorded: a start that failed
                // had recorded none of what it started for it, and it came back without them.
                writeResumeRecord(container, notices);
                // Saved before the stop, which saves only a container that ran: one podman made
                // but never started, or that ended at once, kept its profile and its caller's key
                // in the runtime directory alone, and a reboot lost the key its caller finds it by.
                new TaskState(context).save(container);
            }
            final TaskControl.Stopped held = new TaskControl(context).stop(container);
            if (!cleanedBy(held, notices)) return failedIfZero(code);
            if (!launchState.handedOver) {
                heldNothing(container);
            }
            notices.notice(
                    Notice.said(
                            "kept      "
                                    + container
                                    + (limited
                                            ? " - its time limit passed, so nothing was removed"
                                            : " - it failed, so nothing was removed")));
            if (held.work() != null) {
                notices.notice(Notice.said("          it holds " + held.work()));
            }
            notices.notice(
                    Notice.said(
                            "          look with 'porelo task list', go back in with"
                                    + " 'porelo task attach "
                                    + container
                                    + "'"));
            notices.notice(Notice.said("          - which offers to start it again -"));
            notices.notice(
                    Notice.said("          discard with 'porelo task remove " + container + "'"));
            notices.flush();
        } else if (!kept) {
            // The same question 'task remove' asks before it removes anything. A workspace is in
            // the container's own writable layer, so this remove destroys it - and asking there but
            // not here was the difference between refusing to discard unreviewed work and
            // discarding it because somebody typed 'exit'. Only answerable while the container
            // runs, which it still is: the shell was an exec beside 'sleep infinity'. Not asked of
            // a task that only read: whatever it wrote is nothing it can hand on.
            final String held =
                    !reading && exists && context.podman().pidOf(container).orElse(0L) > 0
                            ? new TaskControl(context).heldBy(container).phrase()
                            : null;
            if (held == null) {
                // The ordinary ending, as 'task remove' ends a task: the container, and its account
                // in the project's conversations, its tokens and its mailbox with it. Removed with
                // the container alone, the account stayed at the transport, and a prune later
                // forgot the only credential that could retire it.
                if (recorded != null) {
                    final TaskControl.Stopped removed =
                            new TaskControl(context).remove(container, false, true);
                    if (!cleanedBy(removed, notices)) return failedIfZero(code);
                } else {
                    unmade = true;
                }
            } else {
                // Stopped rather than left up, for the reason the failed branch is: a task nobody
                // is watching that still holds a firewall, a gate and a credential proxy is not
                // kept, it is abandoned.
                final TaskControl.Stopped stopped = new TaskControl(context).stop(container);
                if (!cleanedBy(stopped, notices)) return failedIfZero(code);
                notices.notice(
                        Notice.said(
                                "kept      "
                                        + container
                                        + " - it holds "
                                        + held
                                        + " that never reached the gate"));
                notices.notice(
                        Notice.said(
                                "          go back in with 'porelo task attach "
                                        + container
                                        + "',"
                                        + " which offers to start it again,"));
                notices.notice(
                        Notice.said(
                                "          push it with 'porelo task remove "
                                        + container
                                        + " --rescue'"
                                        + " while it runs,"));
                notices.notice(
                        Notice.said(
                                "          or discard it with 'porelo task remove "
                                        + container
                                        + " --force'"));
                notices.flush();
            }
        }
        if (kept && reading && exists) {
            // Stopped, never left running: one left up after its session held its project's trees
            // with nobody watching.
            final TaskControl.Stopped stopped = new TaskControl(context).stop(container);
            if (!cleanedBy(stopped, notices)) return failedIfZero(code);
            notices.notice(
                    Notice.said("kept      " + container + " - it only read, and is stopped"));
            notices.notice(
                    Notice.said("          remove it with 'porelo task remove " + container + "'"));
            notices.flush();
        }
        if (recorded == null) {
            // Nothing it made runs, whatever of that name does: its helpers are all that is left.
            TaskLifecycle.stopHelpers(context.paths().tasks().containerState(container));
            // And the daemon socket opened for its MCP endpoint, which no stop of a container
            // closes when there is none.
            McpWiring.stop(context, container);
        } else {
            reapOrphans(context, container);
        }
        if (unmade) {
            // After the reaping, which finds the helpers by the pid files in its state.
            forgetUnmade(container, notices);
        }
        return code;
    }

    /**
     * Makes a task's mailbox as it is now, tells its agent how it works and whom it can reach, and
     * writes the guide to all of Porelo in the task.
     *
     * <p>Before its agent starts: an agent takes the guide in when it starts, and a missing one is
     * never added to its command. The guide's directory is made only with the task, before its
     * container, which mounts it; a task made before has no mount for it, and a directory made now
     * would point its agent at a file it cannot see.
     *
     * @param project The task's project.
     * @param container The task.
     * @param created Whether the task is being made now, rather than started again.
     * @throws java.io.IOException Writing failed.
     */
    /** Whether a new task pushes through a gate. */
    private boolean gatedAtStart() {
        return !launchState.request.noGate()
                && !launchState.request.reads()
                && !launchState.request.readOnly();
    }

    /**
     * What a task's recorded gate judges by: whether it has one, and the trailers on its command
     * line.
     *
     * @param gated Whether the task was started with a gate.
     * @param trailers The accepted values by trailer name its gate refuses pushes without; empty
     *     for none.
     */
    record RecordedGate(boolean gated, java.util.Map<String, java.util.List<String>> trailers) {}

    /**
     * Reads the task's gate from the helpers its start recorded, as a resume starts it again: the
     * runtime directory's first, the durable record's after a reboot.
     */
    private RecordedGate recordedGate(final String container) {
        TaskHelpers saved = TaskHelpers.readFrom(context.paths().tasks().containerState(container));
        if (saved.helpers().isEmpty()) {
            saved = TaskHelpers.readFrom(context.paths().tasks().taskRecord(container));
        }
        return recordedGate(saved);
    }

    /**
     * Reads a gate from recorded helpers.
     *
     * @param saved The helpers a start recorded.
     * @return Whether a gate is among them, and the trailers its command line names.
     */
    static RecordedGate recordedGate(final TaskHelpers saved) {
        return saved.helpers().stream()
                .filter(helper -> "gate".equals(helper.name()))
                .findFirst()
                .map(gate -> new RecordedGate(true, GateWiring.recordedTrailers(gate.command())))
                .orElse(new RecordedGate(false, java.util.Map.of()));
    }

    private void informed(final Project project, final String container, final boolean created)
            throws java.io.IOException {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        final TaskGuide guide = new TaskGuide(context.paths(), container);
        final TaskResult result = new TaskResult(context.paths());
        final TaskGiven files = new TaskGiven(context.paths());
        if (created) {
            // What an earlier task of this name handed back goes with this one's making.
            result.forget(container);
            if (launchState.request.result() != null) {
                result.prepare(container, launchState.request.result());
            }
            // And what it was given: this one has only its own.
            files.prepare(container, launchState.request.given());
        }
        if (created || guide.exists()) {
            // A task brought back has no values in hand; its record has the ones it was made with,
            // so the guide says the same after a resume.
            final java.util.Map<String, String> started = new java.util.LinkedHashMap<>();
            if (!launchState.values.isEmpty()) {
                launchState.values.forEach((name, given) -> started.put(name, given.joined()));
            } else {
                TaskInventory.parametersGiven(context.paths().tasks().containerState(container))
                        .forEach(
                                (name, given) ->
                                        started.put(name, String.join("\n", given.values())));
            }
            final java.util.Map<String, java.util.Map.Entry<String, String>> told =
                    new java.util.LinkedHashMap<>();
            started.forEach(
                    (name, value) -> {
                        final var declared = project.parameters().declared().get(name);
                        told.put(
                                name,
                                new java.util.AbstractMap.SimpleImmutableEntry<>(
                                        value, declared == null ? null : declared.env()));
                    });
            // What it reads is what its directory holds, so a task brought back is told the same.
            final TaskRepositories reading = new TaskRepositories(context.paths(), container);
            // Its endpoint from the file the daemon reads for it, so a task brought back is told
            // what it has now.
            // A new task's from its start; one brought back is told what its recorded gate judges
            // by.
            final java.util.Map<String, java.util.List<String>> trailers =
                    created
                            ? (gatedAtStart() ? launchState.trailers : java.util.Map.of())
                            : recordedGate(container).trailers();
            TaskGuideText.write(
                    guide,
                    mailbox.exists(),
                    told,
                    reading.exists()
                            ? new TaskGuideText.Reading(reading.names(), reading.single())
                            : null,
                    result.hasBox(container) ? result.name(container) : null,
                    files.names(container),
                    McpWiring.told(context, container, project.name()),
                    trailers);
        }
        if (!mailbox.exists()) {
            return;
        }
        mailbox.create();
        // After its record, which a new start writes before its mailbox: a removal forgets the
        // record before the mailbox goes, and what is left in it stays a reader's.
        ReadingTasks.mark(context, container);
        final MessageWatch watch = new MessageWatch(context, java.time.Duration.ZERO);
        MailboxGuide.write(
                mailbox,
                watch.withSiblings(project, container),
                watch.self(container, project.name()));
    }
}
