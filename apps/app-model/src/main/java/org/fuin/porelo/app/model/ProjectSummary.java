package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;

/**
 * One project, as much as this machine can say about it.
 *
 * @param name Project name, as its file declares it.
 * @param securityClass Its class, or {@code null} when no task recorded one.
 * @param file Absolute path of its {@code project.yml}, or {@code null} when unknown or when the
 *     recorded one is no longer there.
 * @param mirror The gate's mirror for it, or {@code null} when it has never used the gate.
 * @param pending How many pushes are waiting for review in that mirror.
 * @param tasks How many tasks of this project exist right now, running or stopped.
 * @param running How many of those are up. A project with none is not idle by mistake - a stopped
 *     task keeps its workspace and can be resumed - so both numbers are reported rather than one
 *     being inferred from the other.
 * @param lastUsed Latest recorded task start or message event, ISO-8601, or "".
 * @param carried Whether a host carries it for this person and it has no file here yet.
 * @param hostFileError The host file and why it does not read, or {@code null}.
 * @param hostedHere Whether this machine is a host of the project for this person: its host file is
 *     here, readable or not. The one field that decides it, never {@code hostState}.
 * @param fileError Why the project file here does not read, or {@code null} when it reads or there
 *     is none.
 * @param hostTakingDone Completed copies in a live taking run, or {@code null} while counting.
 * @param hostTakingTotal Repositories to copy in that run, or {@code null} while counting.
 * @param hostTakingSince The run's UTC start, or {@code null} outside taking.
 */
public record ProjectSummary(
        String name,
        @Nullable String securityClass,
        @Nullable String file,
        @Nullable String mirror,
        int pending,
        int tasks,
        int running,
        boolean prepared,
        Readiness readiness,
        org.fuin.porelo.gate.UpstreamDistance.Distance behind,
        List<ProjectRepositorySummary> repositories,
        String lastUsed,
        boolean carried,
        @Nullable String hostState,
        @Nullable String hostWhy,
        @Nullable Integer hostTakingDone,
        @Nullable Integer hostTakingTotal,
        @Nullable String hostTakingSince,
        @Nullable String hostFileError,
        boolean hostedHere,
        @Nullable String fileError) {

    /**
     * Returns this project with its image state filled in.
     *
     * @param built Whether an image for it exists.
     * @return A copy.
     */
    ProjectSummary classed(@Nullable String named) {
        return named == null ? this : toBuilder().securityClass(named).build();
    }

    ProjectSummary prepared(boolean built, Readiness state) {
        return toBuilder().prepared(built).readiness(state).build();
    }

    /**
     * Returns this project with the repositories it names filled in.
     *
     * <p>The project's own first, then the ones its file names. Reported rather than left to be
     * inferred from the one mirror a reader can see: a listing that showed one line per project
     * would imply a project is one repository, which is what it is not.
     *
     * @param named What the project file says.
     * @return A copy.
     */
    ProjectSummary repositories(List<ProjectRepositorySummary> named) {
        return toBuilder().repositories(named).build();
    }

    /**
     * Returns this project with its last use filled in.
     *
     * @param used Latest recorded use, or "".
     * @return A copy.
     */
    ProjectSummary lastUsed(String used) {
        return toBuilder().lastUsed(used).build();
    }

    /**
     * Returns this project as a host carries it, before its first take. A file of the same name
     * written here is not the project's: the take decides, and places the host's over it.
     *
     * @return A copy.
     */
    ProjectSummary asCarried() {
        return toBuilder().file(null).carried(true).build();
    }

    /**
     * Returns this project with its last measured upstream distance filled in.
     *
     * @param distance What was last measured.
     * @return A copy.
     */
    ProjectSummary behind(org.fuin.porelo.gate.UpstreamDistance.Distance distance) {
        return toBuilder().behind(distance).build();
    }

    ProjectSummary hostStatus(HostCentral.@Nullable Status status) {
        if (status == null) return this;
        return toBuilder()
                .repositories(
                        repositories.stream()
                                .map(repository -> repository.hostStatus(status))
                                .toList())
                .carried(carried && status.permitsCarrying())
                .hostState(status.state())
                .hostWhy(status.why())
                .hostTakingDone(status.takingDone())
                .hostTakingTotal(status.takingTotal())
                .hostTakingSince(status.takingSince())
                .build();
    }

    ProjectSummary hostFileError(@Nullable String error) {
        return toBuilder().hostFileError(error).build();
    }

    ProjectSummary hostedHere(boolean hosted) {
        return toBuilder().hostedHere(hosted).build();
    }

    ProjectSummary fileError(@Nullable String error) {
        return toBuilder().fileError(error).build();
    }

    /**
     * Returns this project as plain values, for a caller that has to put it on a wire.
     *
     * @param projectReader The reader, including the caller's placement.
     * @return The project, with {@code null} replaced by an empty string so the map is
     *     representable in every encoding a client might use.
     */
    public Map<String, Object> asMap(final ProjectReader projectReader) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("lastUsed", lastUsed);
        map.put("securityClass", securityClass == null ? "" : securityClass);
        map.put("file", file == null ? "" : file);
        map.put("carried", carried);
        if (hostState != null) map.put("hostState", hostState);
        if (hostWhy != null) map.put("hostWhy", hostWhy);
        if (hostTakingDone != null) map.put("hostTakingDone", hostTakingDone);
        if (hostTakingTotal != null) map.put("hostTakingTotal", hostTakingTotal);
        if (hostTakingSince != null) map.put("hostTakingSince", hostTakingSince);
        if (hostFileError != null) map.put("hostFileError", hostFileError);
        map.put("hostedHere", hostedHere);
        map.put("mirror", mirror == null ? "" : mirror);
        map.put("pending", pending);
        map.put("tasks", tasks);
        map.put("running", running);
        // Whether a task can start here without building an image first. Not a claim that the
        // image matches the project file as it stands now - only that one is there.
        map.put("prepared", prepared);
        map.put("preparedState", readiness.name());
        // Three fields, not one. A bare number would have to be shown as though it were
        // current, and the only thing worse than a stale answer is a stale answer that looks
        // fresh - so the age travels with it, and the reason says whether there is a number at
        // all.
        map.put("behind", behind.behind());
        map.put("behindMeasured", behind.measured() == null ? "" : behind.measured().toString());
        map.put("behindReason", behind.reason().name());
        map.put("behindDetail", behind.detail() == null ? "" : behind.detail());
        // The repositories themselves, not a count and not just names: a client offering the
        // choice at task start needs the names, and a project view needs each one's own mirror,
        // pending count and distance. A number would send it back to read the file.
        map.put(
                "repositories",
                repositories.stream().map(ProjectRepositorySummary::asMap).toList());
        // What project.yml names under 'credentials:', read from the file this row is for:
        // names and destinations, never a value.
        Map<String, String> credentials = Map.of();
        if (file != null) {
            try {
                credentials = projectReader.read(java.nio.file.Path.of(file)).credentials();
            } catch (RuntimeException ex) {
                credentials = Map.of();
            }
        }
        map.put("credentials", credentials);
        return map;
    }

    /**
     * Returns a builder that demands every component in {@link Builder#REQUIRED} and gives the
     * others their defaults.
     *
     * @return An empty builder.
     */
    static Builder builder() {
        return new Builder();
    }

    /**
     * Returns a builder holding every component of this one, the required ones counted as given.
     *
     * @return A builder that builds an equal copy until a setter changes it.
     */
    Builder toBuilder() {
        final Builder builder = new Builder();
        builder.name = name;
        builder.securityClass = securityClass;
        builder.file = file;
        builder.mirror = mirror;
        builder.pending = pending;
        builder.tasks = tasks;
        builder.running = running;
        builder.prepared = prepared;
        builder.readiness = readiness;
        builder.behind = behind;
        builder.repositories = repositories;
        builder.lastUsed = lastUsed;
        builder.carried = carried;
        builder.hostState = hostState;
        builder.hostWhy = hostWhy;
        builder.hostTakingDone = hostTakingDone;
        builder.hostTakingTotal = hostTakingTotal;
        builder.hostTakingSince = hostTakingSince;
        builder.hostFileError = hostFileError;
        builder.hostedHere = hostedHere;
        builder.fileError = fileError;
        builder.supplied.addAll(Builder.REQUIRED);
        return builder;
    }

    /**
     * Builds a {@link ProjectSummary}: the one way one is made apart from its canonical
     * constructor. A required component left out fails at {@link #build()}, naming it, never later
     * as a value nobody gave.
     */
    static final class Builder {

        /**
         * The components a build demands; every other one has the default its field starts with.
         */
        static final java.util.List<String> REQUIRED =
                java.util.List.of(
                        "name", "securityClass", "file", "mirror", "pending", "tasks", "running");

        private final java.util.Set<String> supplied = new java.util.HashSet<>();

        private @Nullable String name;
        private @Nullable String securityClass;
        private @Nullable String file;
        private @Nullable String mirror;
        private int pending;
        private int tasks;
        private int running;
        private boolean prepared;
        private Readiness readiness = Readiness.ABSENT;
        private org.fuin.porelo.gate.UpstreamDistance.Distance behind =
                org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked();
        private List<ProjectRepositorySummary> repositories = List.of();
        private String lastUsed = "";
        private boolean carried;
        private @Nullable String hostState;
        private @Nullable String hostWhy;
        private @Nullable Integer hostTakingDone;
        private @Nullable Integer hostTakingTotal;
        private @Nullable String hostTakingSince;
        private @Nullable String hostFileError;
        private boolean hostedHere;
        private @Nullable String fileError;

        private Builder() {}

        /**
         * Sets {@code name}.
         *
         * @param value Project name, as its file declares it.
         * @return This builder.
         */
        public Builder name(final String value) {
            this.name = java.util.Objects.requireNonNull(value, "name");
            supplied.add("name");
            return this;
        }

        /**
         * Sets {@code securityClass}.
         *
         * @param value Its class, or {@code null} when no task recorded one.
         * @return This builder.
         */
        public Builder securityClass(final @Nullable String value) {
            this.securityClass = value;
            supplied.add("securityClass");
            return this;
        }

        /**
         * Sets {@code file}.
         *
         * @param value Absolute path of its {@code project.yml}, or {@code null} when unknown or
         *     when the recorded one is no longer there.
         * @return This builder.
         */
        public Builder file(final @Nullable String value) {
            this.file = value;
            supplied.add("file");
            return this;
        }

        /**
         * Sets {@code mirror}.
         *
         * @param value The gate's mirror for it, or {@code null} when it has never used the gate.
         * @return This builder.
         */
        public Builder mirror(final @Nullable String value) {
            this.mirror = value;
            supplied.add("mirror");
            return this;
        }

        /**
         * Sets {@code pending}.
         *
         * @param value How many pushes are waiting for review in that mirror.
         * @return This builder.
         */
        public Builder pending(final int value) {
            this.pending = value;
            supplied.add("pending");
            return this;
        }

        /**
         * Sets {@code tasks}.
         *
         * @param value How many tasks of this project exist right now, running or stopped.
         * @return This builder.
         */
        public Builder tasks(final int value) {
            this.tasks = value;
            supplied.add("tasks");
            return this;
        }

        /**
         * Sets {@code running}.
         *
         * @param value How many of those are up. A project with none is not idle by mistake - a
         *     stopped task keeps its workspace and can be resumed - so both numbers are reported
         *     rather than one being inferred from the other.
         * @return This builder.
         */
        public Builder running(final int value) {
            this.running = value;
            supplied.add("running");
            return this;
        }

        /**
         * Sets {@code prepared}. Defaults to {@code false}.
         *
         * @param value The value of {@code prepared}.
         * @return This builder.
         */
        public Builder prepared(final boolean value) {
            this.prepared = value;
            supplied.add("prepared");
            return this;
        }

        /**
         * Sets {@code readiness}. Defaults to {@code Readiness.ABSENT}.
         *
         * @param value The value of {@code readiness}.
         * @return This builder.
         */
        public Builder readiness(final Readiness value) {
            this.readiness = java.util.Objects.requireNonNull(value, "readiness");
            supplied.add("readiness");
            return this;
        }

        /**
         * Sets {@code behind}. Defaults to {@code
         * org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked()}.
         *
         * @param value The value of {@code behind}.
         * @return This builder.
         */
        public Builder behind(final org.fuin.porelo.gate.UpstreamDistance.Distance value) {
            this.behind = java.util.Objects.requireNonNull(value, "behind");
            supplied.add("behind");
            return this;
        }

        /**
         * Sets {@code repositories}. Defaults to {@code List.of()}.
         *
         * @param value The value of {@code repositories}.
         * @return This builder.
         */
        public Builder repositories(final List<ProjectRepositorySummary> value) {
            this.repositories = java.util.Objects.requireNonNull(value, "repositories");
            supplied.add("repositories");
            return this;
        }

        /**
         * Sets {@code lastUsed}. Defaults to the empty string.
         *
         * @param value Latest recorded task start or message event, ISO-8601, or "".
         * @return This builder.
         */
        public Builder lastUsed(final String value) {
            this.lastUsed = java.util.Objects.requireNonNull(value, "lastUsed");
            supplied.add("lastUsed");
            return this;
        }

        /**
         * Sets {@code carried}. Defaults to {@code false}.
         *
         * @param value Whether a host carries it for this person and it has no file here yet.
         * @return This builder.
         */
        public Builder carried(final boolean value) {
            this.carried = value;
            supplied.add("carried");
            return this;
        }

        /**
         * Sets {@code hostState}. Defaults to {@code null}.
         *
         * @param value The value of {@code hostState}.
         * @return This builder.
         */
        public Builder hostState(final @Nullable String value) {
            this.hostState = value;
            supplied.add("hostState");
            return this;
        }

        /**
         * Sets {@code hostWhy}. Defaults to {@code null}.
         *
         * @param value The value of {@code hostWhy}.
         * @return This builder.
         */
        public Builder hostWhy(final @Nullable String value) {
            this.hostWhy = value;
            supplied.add("hostWhy");
            return this;
        }

        /**
         * Sets {@code hostTakingDone}. Defaults to {@code null}.
         *
         * @param value Completed copies in a live taking run, or {@code null} while counting.
         * @return This builder.
         */
        public Builder hostTakingDone(final @Nullable Integer value) {
            this.hostTakingDone = value;
            supplied.add("hostTakingDone");
            return this;
        }

        /**
         * Sets {@code hostTakingTotal}. Defaults to {@code null}.
         *
         * @param value Repositories to copy in that run, or {@code null} while counting.
         * @return This builder.
         */
        public Builder hostTakingTotal(final @Nullable Integer value) {
            this.hostTakingTotal = value;
            supplied.add("hostTakingTotal");
            return this;
        }

        /**
         * Sets {@code hostTakingSince}. Defaults to {@code null}.
         *
         * @param value The run's UTC start, or {@code null} outside taking.
         * @return This builder.
         */
        public Builder hostTakingSince(final @Nullable String value) {
            this.hostTakingSince = value;
            supplied.add("hostTakingSince");
            return this;
        }

        /**
         * Sets {@code hostFileError}. Defaults to {@code null}.
         *
         * @param value The host file and why it does not read, or {@code null}.
         * @return This builder.
         */
        public Builder hostFileError(final @Nullable String value) {
            this.hostFileError = value;
            supplied.add("hostFileError");
            return this;
        }

        /**
         * Sets {@code hostedHere}. Defaults to {@code false}.
         *
         * @param value Whether this machine is a host of the project for this person.
         * @return This builder.
         */
        public Builder hostedHere(final boolean value) {
            this.hostedHere = value;
            supplied.add("hostedHere");
            return this;
        }

        /**
         * Sets {@code fileError}. Defaults to {@code null}.
         *
         * @param value Why the project file here does not read, or {@code null} when it reads or
         *     there is none.
         * @return This builder.
         */
        public Builder fileError(final @Nullable String value) {
            this.fileError = value;
            supplied.add("fileError");
            return this;
        }

        /**
         * Builds the ProjectSummary.
         *
         * @return The ProjectSummary.
         * @throws IllegalStateException When a required component was not given.
         */
        public ProjectSummary build() {
            final java.util.List<String> missing =
                    REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException(
                        "ProjectSummary is missing: " + String.join(", ", missing));
            }
            return new ProjectSummary(
                    java.util.Objects.requireNonNull(name, "name"),
                    securityClass,
                    file,
                    mirror,
                    pending,
                    tasks,
                    running,
                    prepared,
                    readiness,
                    behind,
                    repositories,
                    lastUsed,
                    carried,
                    hostState,
                    hostWhy,
                    hostTakingDone,
                    hostTakingTotal,
                    hostTakingSince,
                    hostFileError,
                    hostedHere,
                    fileError);
        }
    }
}
