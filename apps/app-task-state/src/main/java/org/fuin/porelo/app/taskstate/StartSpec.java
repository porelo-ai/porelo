package org.fuin.porelo.app.taskstate;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.runtime.ImageLayers;
import org.jspecify.annotations.Nullable;

/**
 * What {@link TaskRunner#start(StartSpec)} starts a container for one task with.
 *
 * <p>The name is part of it rather than returned, so that a caller can clean up a container that
 * was created but failed to start. Returning it would leave that container behind, because the
 * failure happens before the return.
 *
 * @param project The project.
 * @param repository Which of its repositories the task works on.
 * @param commit The verified commit of that repository the task starts from, or "" for none.
 * @param container Container name.
 * @param layers What the agent and the project add to the image.
 * @param environment Variables to set inside the container. Phantom tokens only.
 * @param allowedDomains Domains the container's resolver will answer for.
 * @param wiring Host-side endpoints this container is attached to.
 * @param out Where progress is reported.
 * @param progress Build and container transitions.
 * @param task The logical task its sidecar names.
 * @param shortName The task's original short spelling for its sidecar, or {@code null}.
 * @param startGate What the container is made, recorded and first started through.
 * @param containerImages The full names of the images the task's builds may start containers from;
 *     empty for a task whose builds start none.
 * @param exchange The directory of this host the person had mounted, or {@code null} for none.
 */
public record StartSpec(
        Project project,
        Repository repository,
        String commit,
        String container,
        ImageLayers layers,
        Map<String, String> environment,
        List<String> allowedDomains,
        TaskWiring wiring,
        PrintWriter out,
        TaskRunner.StartProgress progress,
        String task,
        @Nullable String shortName,
        TaskRunner.StartGate startGate,
        List<String> containerImages,
        @Nullable Exchange exchange) {

    /**
     * A directory of this host that is mounted into the task.
     *
     * @param directory It, checked and held open.
     * @param accepted When the person accepted the reminder.
     */
    public record Exchange(HostDirectories.Pinned directory, java.time.Instant accepted) {}

    /** Reports nothing: what a start that names no progress is given. */
    private static final TaskRunner.StartProgress NO_PROGRESS =
            new TaskRunner.StartProgress() {
                /** {@inheritDoc} */
                @Override
                public void imageStarted() {}

                /** {@inheritDoc} */
                @Override
                public void imageDone() {}

                /** {@inheritDoc} */
                @Override
                public void containerStarted() {}

                /** {@inheritDoc} */
                @Override
                public void containerDone() {}
            };

    /**
     * Returns a builder that demands {@code project}, {@code container} and {@code out}, and gives
     * every other component its default.
     *
     * @return An empty builder.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns a builder holding every component of this one, each counted as given.
     *
     * @return A builder that builds an equal copy until a setter changes it.
     */
    public Builder toBuilder() {
        return new Builder()
                .project(project)
                .repository(repository)
                .commit(commit)
                .container(container)
                .layers(layers)
                .environment(environment)
                .allowedDomains(allowedDomains)
                .wiring(wiring)
                .out(out)
                .progress(progress)
                .task(task)
                .shortName(shortName)
                .startGate(startGate)
                .containerImages(containerImages)
                .exchange(exchange);
    }

    /**
     * Builds a {@link StartSpec}: the one way one is made apart from its canonical constructor. A
     * required component left out fails at {@link #build()}, naming it.
     */
    public static final class Builder {

        /** The components a build demands; every other one has a default. */
        static final List<String> REQUIRED = List.of("project", "container", "out");

        private final java.util.Set<String> supplied = new java.util.HashSet<>();
        private @Nullable Project project;
        private @Nullable Repository repository;
        private boolean repositoryGiven;
        private String commit = "";
        private @Nullable String container;
        private ImageLayers layers = ImageLayers.none();
        private Map<String, String> environment = Map.of();
        private List<String> allowedDomains = List.of();
        private TaskWiring wiring = TaskWiring.none();
        private @Nullable PrintWriter out;
        private TaskRunner.StartProgress progress = NO_PROGRESS;
        private @Nullable String task;
        private boolean taskGiven;
        private @Nullable String shortName;
        private TaskRunner.StartGate startGate = TaskRunner.StartGate.OPEN;

        private List<String> containerImages = List.of();

        private @Nullable Exchange exchange;

        private Builder() {}

        /**
         * Sets {@code exchange}. Defaults to {@code null}.
         *
         * @param value The directory of this host the person had mounted, or {@code null}.
         * @return This builder.
         */
        public Builder exchange(final @Nullable Exchange value) {
            this.exchange = value;
            return this;
        }

        /**
         * Sets {@code containerImages}. Defaults to {@code List.of()}.
         *
         * @param value The full names of the images its builds may start containers from.
         * @return This builder.
         */
        public Builder containerImages(final List<String> value) {
            this.containerImages = List.copyOf(value);
            return this;
        }

        /**
         * Sets {@code startGate}. Defaults to {@link TaskRunner.StartGate#OPEN}.
         *
         * @param value What the container is made, recorded and first started through.
         * @return This builder.
         */
        public Builder startGate(final TaskRunner.StartGate value) {
            this.startGate = Objects.requireNonNull(value, "startGate");
            return this;
        }

        /**
         * Sets {@code project}.
         *
         * @param value The project.
         * @return This builder.
         */
        public Builder project(final Project value) {
            this.project = Objects.requireNonNull(value, "project");
            supplied.add("project");
            return this;
        }

        /**
         * Sets {@code repository}. Defaults to the project's own repository.
         *
         * @param value Which of its repositories the task works on.
         * @return This builder.
         */
        public Builder repository(final Repository value) {
            this.repository = Objects.requireNonNull(value, "repository");
            this.repositoryGiven = true;
            return this;
        }

        /**
         * Sets {@code commit}, which only a repository given outright may carry. Defaults to the
         * empty string.
         *
         * @param value The verified commit, or "" for none.
         * @return This builder.
         */
        public Builder commit(final String value) {
            this.commit = Objects.requireNonNull(value, "commit");
            return this;
        }

        /**
         * Sets {@code container}.
         *
         * @param value Container name.
         * @return This builder.
         */
        public Builder container(final String value) {
            this.container = Objects.requireNonNull(value, "container");
            supplied.add("container");
            return this;
        }

        /**
         * Sets {@code layers}. Defaults to {@link ImageLayers#none()}.
         *
         * @param value What the agent and the project add to the image.
         * @return This builder.
         */
        public Builder layers(final ImageLayers value) {
            this.layers = Objects.requireNonNull(value, "layers");
            return this;
        }

        /**
         * Sets {@code environment}. Defaults to none.
         *
         * @param value Variables to set inside the container. Phantom tokens only.
         * @return This builder.
         */
        public Builder environment(final Map<String, String> value) {
            this.environment = Objects.requireNonNull(value, "environment");
            return this;
        }

        /**
         * Sets {@code allowedDomains}. Defaults to none.
         *
         * @param value Domains the container's resolver will answer for.
         * @return This builder.
         */
        public Builder allowedDomains(final List<String> value) {
            this.allowedDomains = Objects.requireNonNull(value, "allowedDomains");
            return this;
        }

        /**
         * Sets {@code wiring}. Defaults to {@link TaskWiring#none()}.
         *
         * @param value Host-side endpoints this container is attached to.
         * @return This builder.
         */
        public Builder wiring(final TaskWiring value) {
            this.wiring = Objects.requireNonNull(value, "wiring");
            return this;
        }

        /**
         * Sets {@code out}.
         *
         * @param value Where progress is reported.
         * @return This builder.
         */
        public Builder out(final PrintWriter value) {
            this.out = Objects.requireNonNull(value, "out");
            supplied.add("out");
            return this;
        }

        /**
         * Sets {@code progress}. Defaults to reporting nothing.
         *
         * @param value Build and container transitions.
         * @return This builder.
         */
        public Builder progress(final TaskRunner.StartProgress value) {
            this.progress = Objects.requireNonNull(value, "progress");
            return this;
        }

        /**
         * Sets {@code task}; the empty string is a value like any other. Defaults to the logical
         * task the container's name holds.
         *
         * @param value The logical task its sidecar names.
         * @return This builder.
         */
        public Builder task(final String value) {
            this.task = Objects.requireNonNull(value, "task");
            this.taskGiven = true;
            return this;
        }

        /**
         * Sets {@code shortName}. Defaults to {@code null}.
         *
         * @param value The task's original short spelling, or {@code null}.
         * @return This builder.
         */
        public Builder shortName(final @Nullable String value) {
            this.shortName = value;
            return this;
        }

        /**
         * Builds the start's spec, with the defaults that depend on the project and the container
         * computed only for what was not given.
         *
         * @return The spec.
         * @throws IllegalStateException When a required component was not given, or a commit was
         *     given for a repository that was not: a commit named for the wrong repository would be
         *     the wrong provenance.
         */
        public StartSpec build() {
            final List<String> missing =
                    REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException(
                        "StartSpec is missing: " + String.join(", ", missing));
            }
            if (!commit.isEmpty() && !repositoryGiven) {
                throw new IllegalStateException(
                        "StartSpec names commit " + commit + " without the repository it is of");
            }
            final Project chosen = Objects.requireNonNull(project, "project");
            final String named = Objects.requireNonNull(container, "container");
            return new StartSpec(
                    chosen,
                    repositoryGiven
                            ? Objects.requireNonNull(repository, "repository")
                            : chosen.ownRepository(),
                    commit,
                    named,
                    layers,
                    environment,
                    allowedDomains,
                    wiring,
                    Objects.requireNonNull(out, "out"),
                    progress,
                    taskGiven
                            ? Objects.requireNonNull(task, "task")
                            : ContainerName.taskIn(chosen.name(), named),
                    shortName,
                    startGate,
                    containerImages,
                    exchange);
        }
    }
}
