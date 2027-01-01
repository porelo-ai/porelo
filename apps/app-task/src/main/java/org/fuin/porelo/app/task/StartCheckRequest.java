package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.project.Parameters;
import org.jspecify.annotations.Nullable;

/**
 * What {@link StartCheck#check(PoreloContext, StartCheckRequest)} is asked about: the choices a
 * start would be made with. Only checked; no workspace or task is started.
 *
 * @param projectFile The project file, or {@code null}.
 * @param taskName The task's name, or {@code null}.
 * @param agentName Agent to run, or {@code null} for the only one installed.
 * @param providerName Provider to route through, or {@code null}.
 * @param credentialType Overrides the stored credential kind, or {@code null}.
 * @param repository Which repository the task is for, or {@code null}.
 * @param needsRepository Whether this run would have a gate at all: {@code false} for {@code
 *     noGate}.
 * @param credentials The credentials the run adds.
 * @param parameters The values the start hands in, each with where it came from.
 * @param branch The branch named outright, or {@code null} for the one the scheme makes.
 * @param shortName The optional container spelling, or {@code null}.
 * @param allRepositories Whether the task would read every repository of the project.
 * @param readOnly Whether the task would read its one repository.
 * @param given The files the task would be given, by name.
 * @param effort The effort Start would be given, or {@code null} for none; one the agent does not
 *     list is {@link StartCheck.Outcome#EFFORT_REFUSED}.
 * @param from The explicit starting branch, or {@code null}.
 * @param upstream The upstream override, or {@code null}.
 * @param sources The repositories a new checkout would be made of; none for a start on one there.
 * @param checkout Where it would be made, or {@code null}.
 * @param fromLanded The landed work the task would start on, or {@code null}.
 * @param goesOnIn The address of the open pull request the task would go on in, or {@code null}.
 * @param kept What a check a moment ago heard of the repositories, or {@code null} to ask each
 *     anew.
 * @param online Whether the start would choose online for its one task.
 * @param noAgent Whether the task would run no agent, so that none, no provider and no credential
 *     of one is asked for.
 */
public record StartCheckRequest(
        @Nullable Path projectFile,
        @Nullable String taskName,
        @Nullable String agentName,
        @Nullable String providerName,
        @Nullable String credentialType,
        @Nullable String repository,
        boolean needsRepository,
        Map<String, String> credentials,
        Map<String, Parameters.Given> parameters,
        @Nullable String branch,
        @Nullable String shortName,
        boolean allRepositories,
        boolean readOnly,
        Map<String, String> given,
        @Nullable String effort,
        @Nullable String from,
        @Nullable String upstream,
        java.util.List<ChosenSource> sources,
        @Nullable NewCheckout checkout,
        @Nullable LandedBase fromLanded,
        @Nullable String goesOnIn,
        @Nullable KeptAnswers kept,
        boolean online,
        boolean noAgent) {

    /**
     * Returns what the check may take over of a check a moment ago.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param file The project's file.
     * @return It.
     */
    KeptAnswers.Reading keptFor(
            final PoreloContext context, final String project, final Path file) {
        return kept == null
                ? KeptAnswers.Reading.NONE
                : kept.reading(
                        () -> AccessStamp.of(AccessStamp.Parts.of(context), project, file),
                        context.limits());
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
        builder.projectFile = projectFile;
        builder.taskName = taskName;
        builder.agentName = agentName;
        builder.providerName = providerName;
        builder.credentialType = credentialType;
        builder.repository = repository;
        builder.needsRepository = needsRepository;
        builder.credentials = credentials;
        builder.parameters = parameters;
        builder.branch = branch;
        builder.shortName = shortName;
        builder.allRepositories = allRepositories;
        builder.readOnly = readOnly;
        builder.given = given;
        builder.effort = effort;
        builder.from = from;
        builder.upstream = upstream;
        builder.sources = sources;
        builder.checkout = checkout;
        builder.fromLanded = fromLanded;
        builder.goesOnIn = goesOnIn;
        builder.kept = kept;
        builder.online = online;
        builder.noAgent = noAgent;
        builder.supplied.addAll(Builder.REQUIRED);
        return builder;
    }

    /**
     * Builds a {@link StartCheckRequest}: the one way one is made apart from its canonical
     * constructor. A required component left out fails at {@link #build()}, naming it, never later
     * as a value nobody gave.
     */
    public static final class Builder {

        /**
         * The components a build demands; every other one has the default its field starts with.
         */
        static final java.util.List<String> REQUIRED =
                java.util.List.of("projectFile", "agentName", "providerName", "credentialType");

        private final java.util.Set<String> supplied = new java.util.HashSet<>();

        private @Nullable Path projectFile;
        private @Nullable String taskName;
        private @Nullable String agentName;
        private @Nullable String providerName;
        private @Nullable String credentialType;
        private @Nullable String repository;
        private boolean needsRepository = true;
        private Map<String, String> credentials = Map.of();
        private Map<String, Parameters.Given> parameters = Map.of();
        private @Nullable String branch;
        private @Nullable String shortName;
        private boolean allRepositories;
        private boolean readOnly;
        private Map<String, String> given = Map.of();
        private @Nullable String effort;
        private @Nullable String from;
        private @Nullable String upstream;
        private java.util.List<ChosenSource> sources = java.util.List.of();
        private @Nullable NewCheckout checkout;

        private @Nullable LandedBase fromLanded;

        private @Nullable String goesOnIn;

        private @Nullable KeptAnswers kept;
        private boolean online;
        private boolean noAgent;

        private Builder() {}

        /**
         * Sets {@code projectFile}.
         *
         * @param value The project file, or {@code null}.
         * @return This builder.
         */
        public Builder projectFile(final @Nullable Path value) {
            this.projectFile = value;
            supplied.add("projectFile");
            return this;
        }

        /**
         * Sets {@code taskName}. Defaults to {@code null}.
         *
         * @param value The task's name, or {@code null}.
         * @return This builder.
         */
        public Builder taskName(final @Nullable String value) {
            this.taskName = value;
            supplied.add("taskName");
            return this;
        }

        /**
         * Sets {@code agentName}.
         *
         * @param value Agent to run, or {@code null} for the only one installed.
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
         * @param value Provider to route through, or {@code null}.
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
         * @param value Overrides the stored credential kind, or {@code null}.
         * @return This builder.
         */
        public Builder credentialType(final @Nullable String value) {
            this.credentialType = value;
            supplied.add("credentialType");
            return this;
        }

        /**
         * Sets {@code repository}. Defaults to {@code null}.
         *
         * @param value Which repository the task is for, or {@code null}.
         * @return This builder.
         */
        public Builder repository(final @Nullable String value) {
            this.repository = value;
            supplied.add("repository");
            return this;
        }

        /**
         * Sets {@code needsRepository}. Defaults to {@code true}.
         *
         * @param value Whether this run would have a gate at all: {@code false} for {@code noGate}.
         * @return This builder.
         */
        public Builder needsRepository(final boolean value) {
            this.needsRepository = value;
            supplied.add("needsRepository");
            return this;
        }

        /**
         * Sets {@code credentials}. Defaults to {@code Map.of()}.
         *
         * @param value The credentials the run adds.
         * @return This builder.
         */
        public Builder credentials(final Map<String, String> value) {
            this.credentials = java.util.Objects.requireNonNull(value, "credentials");
            supplied.add("credentials");
            return this;
        }

        /**
         * Sets {@code parameters}. Defaults to {@code Map.of()}.
         *
         * @param value The values the start hands in, each with where it came from.
         * @return This builder.
         */
        public Builder parameters(final Map<String, Parameters.Given> value) {
            this.parameters = java.util.Objects.requireNonNull(value, "parameters");
            supplied.add("parameters");
            return this;
        }

        /**
         * Sets {@code branch}. Defaults to {@code null}.
         *
         * @param value The branch named outright, or {@code null} for the one the scheme makes.
         * @return This builder.
         */
        public Builder branch(final @Nullable String value) {
            this.branch = value;
            supplied.add("branch");
            return this;
        }

        /**
         * Sets {@code shortName}. Defaults to {@code null}.
         *
         * @param value The optional container spelling, or {@code null}.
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
         * @param value Whether the task would read every repository of the project.
         * @return This builder.
         */
        public Builder allRepositories(final boolean value) {
            this.allRepositories = value;
            supplied.add("allRepositories");
            return this;
        }

        /**
         * Sets {@code readOnly}. Defaults to {@code false}.
         *
         * @param value Whether the task would read its one repository.
         * @return This builder.
         */
        public Builder readOnly(final boolean value) {
            this.readOnly = value;
            supplied.add("readOnly");
            return this;
        }

        /**
         * Sets {@code given}. Defaults to {@code Map.of()}.
         *
         * @param value The files the task would be given, by name.
         * @return This builder.
         */
        public Builder given(final Map<String, String> value) {
            this.given = java.util.Objects.requireNonNull(value, "given");
            supplied.add("given");
            return this;
        }

        /**
         * Sets {@code effort}. Defaults to {@code null}.
         *
         * @param value The effort Start would be given, or {@code null} for none; one the agent
         *     does not list is {@link StartCheck.Outcome#EFFORT_REFUSED}.
         * @return This builder.
         */
        public Builder effort(final @Nullable String value) {
            this.effort = value;
            supplied.add("effort");
            return this;
        }

        /**
         * Sets {@code from}. Defaults to {@code null}.
         *
         * @param value The explicit starting branch, or {@code null}.
         * @return This builder.
         */
        public Builder from(final @Nullable String value) {
            this.from = value;
            supplied.add("from");
            return this;
        }

        /**
         * Sets {@code upstream}. Defaults to {@code null}.
         *
         * @param value The upstream override, or {@code null}.
         * @return This builder.
         */
        public Builder upstream(final @Nullable String value) {
            this.upstream = value;
            supplied.add("upstream");
            return this;
        }

        /**
         * Sets {@code sources}. Defaults to none.
         *
         * @param value The repositories a new checkout would be made of.
         * @return This builder.
         */
        public Builder sources(final java.util.List<ChosenSource> value) {
            this.sources = value;
            supplied.add("sources");
            return this;
        }

        /**
         * Sets {@code checkout}. Defaults to {@code null}.
         *
         * @param value Where it would be made, or {@code null}.
         * @return This builder.
         */
        public Builder checkout(final @Nullable NewCheckout value) {
            this.checkout = value;
            supplied.add("checkout");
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
         * Sets {@code kept}. Defaults to {@code null}.
         *
         * @param value What a check a moment ago heard of the repositories, or {@code null}.
         * @return This builder.
         */
        public Builder kept(final @Nullable KeptAnswers value) {
            this.kept = value;
            supplied.add("kept");
            return this;
        }

        /**
         * Sets {@code online}. Defaults to {@code false}.
         *
         * @param value Whether the start would choose online for its one task.
         * @return This builder.
         */
        public Builder online(final boolean value) {
            this.online = value;
            supplied.add("online");
            return this;
        }

        /**
         * Sets {@code noAgent}. Defaults to {@code false}.
         *
         * @param value Whether the task would run no agent.
         * @return This builder.
         */
        public Builder noAgent(final boolean value) {
            this.noAgent = value;
            supplied.add("noAgent");
            return this;
        }

        /**
         * Builds the StartCheckRequest.
         *
         * @return The StartCheckRequest.
         * @throws IllegalStateException When a required component was not given.
         */
        public StartCheckRequest build() {
            final java.util.List<String> missing =
                    REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException(
                        "StartCheckRequest is missing: " + String.join(", ", missing));
            }
            return new StartCheckRequest(
                    projectFile,
                    taskName,
                    agentName,
                    providerName,
                    credentialType,
                    repository,
                    needsRepository,
                    credentials,
                    parameters,
                    branch,
                    shortName,
                    allRepositories,
                    readOnly,
                    given,
                    effort,
                    from,
                    upstream,
                    sources,
                    checkout,
                    fromLanded,
                    goesOnIn,
                    kept,
                    online,
                    noAgent);
        }
    }
}
