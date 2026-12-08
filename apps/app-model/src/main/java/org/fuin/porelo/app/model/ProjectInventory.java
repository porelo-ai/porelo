package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProjectRegistry;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * What projects this machine knows about, from four sources that each know part of it.
 *
 * <p>The CLI renders this and the daemon serializes it, so "what projects are there" is answered
 * once. Nothing here is a store of its own: a project is not something Porelo creates, it is
 * somebody's directory with a {@code project.yml} in it, and this reports what has been seen of one
 * rather than pretending to own it.
 *
 * <ul>
 *   <li>The <strong>follow records</strong> say which projects this machine follows. A project
 *       exists here by being followed, so this is the only source that can name one on a machine
 *       where nothing has run yet - which is every machine on its first day.
 *   <li>The <strong>mirrors directory</strong> holds one repository per project that has ever used
 *       the gate. It outlives every task and is the only durable list of names there is.
 *   <li>The <strong>tasks</strong> that exist say which project each belongs to and how it is
 *       classified, which is how a project with no mirror yet still appears.
 *   <li>The <strong>registry</strong> says where each project's file is, recorded when a task was
 *       started with it - the one thing a remote client cannot work out for itself and needs for
 *       every gate call.
 * </ul>
 */
public final class ProjectInventory {

    /** Suffix of a mirror directory, which is a bare repository. */
    private static final String MIRROR_SUFFIX = ".git";

    /**
     * One project, as much as this machine can say about it.
     *
     * @param name Project name, as its file declares it.
     * @param securityClass Its class, or {@code null} when no task recorded one.
     * @param file Absolute path of its {@code project.yml}, or {@code null} when unknown or when
     *     the recorded one is no longer there.
     * @param mirror The gate's mirror for it, or {@code null} when it has never used the gate.
     * @param pending How many pushes are waiting for review in that mirror.
     * @param tasks How many tasks of this project exist right now, running or stopped.
     * @param running How many of those are up. A project with none is not idle by mistake - a
     *     stopped task keeps its workspace and can be resumed - so both numbers are reported rather
     *     than one being inferred from the other.
     * @param lastUsed Latest recorded task start or message event, ISO-8601, or "".
     * @param carried Whether a host carries it for this person and it has no file here yet.
     * @param hostFileError The host file and why it does not read, or {@code null}.
     * @param hostedHere Whether this machine is a host of the project for this person: its host
     *     file is here, readable or not. The one field that decides it, never {@code hostState}.
     * @param fileError Why the project file here does not read, or {@code null} when it reads or
     *     there is none.
     * @param hostTakingDone Completed copies in a live taking run, or {@code null} while counting.
     * @param hostTakingTotal Repositories to copy in that run, or {@code null} while counting.
     * @param hostTakingSince The run's UTC start, or {@code null} outside taking.
     */
    public record Summary(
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
            List<RepositorySummary> repositories,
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
        Summary classed(@Nullable String named) {
            return named == null ? this : toBuilder().securityClass(named).build();
        }

        Summary prepared(boolean built, Readiness state) {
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
        Summary repositories(List<RepositorySummary> named) {
            return toBuilder().repositories(named).build();
        }

        /**
         * Returns this project with its last use filled in.
         *
         * @param used Latest recorded use, or "".
         * @return A copy.
         */
        Summary lastUsed(String used) {
            return toBuilder().lastUsed(used).build();
        }

        /**
         * Returns this project as a host carries it, before its first take. A file of the same name
         * written here is not the project's: the take decides, and places the host's over it.
         *
         * @return A copy.
         */
        Summary asCarried() {
            return toBuilder().file(null).carried(true).build();
        }

        /**
         * Returns this project with its last measured upstream distance filled in.
         *
         * @param distance What was last measured.
         * @return A copy.
         */
        Summary behind(org.fuin.porelo.gate.UpstreamDistance.Distance distance) {
            return toBuilder().behind(distance).build();
        }

        Summary hostStatus(HostCentral.@Nullable Status status) {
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

        Summary hostFileError(@Nullable String error) {
            return toBuilder().hostFileError(error).build();
        }

        Summary hostedHere(boolean hosted) {
            return toBuilder().hostedHere(hosted).build();
        }

        Summary fileError(@Nullable String error) {
            return toBuilder().fileError(error).build();
        }

        /**
         * Returns this project as plain values, for a caller that has to put it on a wire.
         *
         * @return The project, with {@code null} replaced by an empty string so the map is
         *     representable in every encoding a client might use.
         */
        public Map<String, Object> asMap() {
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
            map.put(
                    "behindMeasured",
                    behind.measured() == null ? "" : behind.measured().toString());
            map.put("behindReason", behind.reason().name());
            map.put("behindDetail", behind.detail() == null ? "" : behind.detail());
            // The repositories themselves, not a count and not just names: a client offering the
            // choice at task start needs the names, and a project view needs each one's own mirror,
            // pending count and distance. A number would send it back to read the file.
            map.put("repositories", repositories.stream().map(RepositorySummary::asMap).toList());
            // What project.yml names under 'credentials:', read from the file this row is for:
            // names and destinations, never a value.
            Map<String, String> credentials = Map.of();
            if (file != null) {
                try {
                    credentials =
                            org.fuin.porelo.core.project.ProjectReader.read(
                                            java.nio.file.Path.of(file))
                                    .credentials();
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
         * Returns a builder holding every component of this one, the required ones counted as
         * given.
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
         * Builds a {@link Summary}: the one way one is made apart from its canonical constructor. A
         * required component left out fails at {@link #build()}, naming it, never later as a value
         * nobody gave.
         */
        static final class Builder {

            /**
             * The components a build demands; every other one has the default its field starts
             * with.
             */
            static final java.util.List<String> REQUIRED =
                    java.util.List.of(
                            "name",
                            "securityClass",
                            "file",
                            "mirror",
                            "pending",
                            "tasks",
                            "running");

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
            private List<RepositorySummary> repositories = List.of();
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
             * @param value Absolute path of its {@code project.yml}, or {@code null} when unknown
             *     or when the recorded one is no longer there.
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
             * @param value The gate's mirror for it, or {@code null} when it has never used the
             *     gate.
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
             *     stopped task keeps its workspace and can be resumed - so both numbers are
             *     reported rather than one being inferred from the other.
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
            public Builder repositories(final List<RepositorySummary> value) {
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
             * @param value Why the project file here does not read, or {@code null} when it reads
             *     or there is none.
             * @return This builder.
             */
            public Builder fileError(final @Nullable String value) {
                this.fileError = value;
                supplied.add("fileError");
                return this;
            }

            /**
             * Builds the ProjectInventory.Summary.
             *
             * @return The ProjectInventory.Summary.
             * @throws IllegalStateException When a required component was not given.
             */
            public Summary build() {
                final java.util.List<String> missing =
                        REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
                if (!missing.isEmpty()) {
                    throw new IllegalStateException(
                            "ProjectInventory.Summary is missing: " + String.join(", ", missing));
                }
                return new Summary(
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

    private final PoreloContext context;

    /** Where a host's files are; another place only in a test. */
    Path hostFiles = OrganizationProjects.HOST_FILES;

    /** Where the host publishes its follow state; another place only in a test. */
    Path centralFiles = HostCentral.DIRECTORY;

    /** Reads root ownership and mode; another reader only in a test. */
    org.fuin.porelo.wire.RootOwnedFile.Attributes centralAttributes = HostCentral.ATTRIBUTES;

    /** Reads the follow process identity; another reader only in a test. */
    org.fuin.porelo.core.process.LinuxProcesses followProcesses =
            new org.fuin.porelo.core.process.LinuxProcesses();

    /**
     * Constructor with the context to read from.
     *
     * @param context Where the paths and the runtime come from.
     */
    public ProjectInventory(PoreloContext context) {
        this.context = context;
    }

    /**
     * Constructor with the context to read from and where a host's files are, for a reader that was
     * itself given another place.
     *
     * @param context Where the paths and the runtime come from.
     * @param hostFiles Where a host's files are.
     */
    public ProjectInventory(PoreloContext context, Path hostFiles) {
        this.context = context;
        this.hostFiles = hostFiles;
    }

    /**
     * Returns every project this machine knows about, alphabetically.
     *
     * <p><strong>Every project, not only the busy ones.</strong> A project with nothing running is
     * the ordinary case - between tasks, or after a run was stopped and can still be resumed - and
     * an interface that only listed active ones would show an empty screen on a machine with a
     * dozen projects on it. Which are active is a number in each row rather than a filter here.
     *
     * @return The projects, empty when none has ever run a task or used the gate.
     */
    public List<Summary> projects() {

        // Read first, because a placed project is in this list from its first start on, whatever
        // else exists of it.
        final OrganizationProjects organization = organization();
        final List<String> placed = new java.util.ArrayList<>();
        try {
            placed.addAll(organization.names());
        } catch (final java.io.IOException ex) {
            // A listing is not the place to fail over a directory.
            placed.clear();
        }

        final Map<String, String> files =
                new LinkedHashMap<>(
                        new ProjectRegistry(context.paths().projects().projectRegistry()).all());
        ProjectSource.writtenNames(context).forEach(name -> files.putIfAbsent(name, ""));
        final Map<String, Summary> found = new LinkedHashMap<>();

        // Always there, even with no repository in it: it is where work goes that no placed
        // project names. Counted for every project, not only one with a mirror of its own: the work
        // of every other repository - all of 'default''s - waits in a mirror below the project's
        // name.
        found.put(
                DefaultProject.NAME,
                Summary.builder()
                        .name(DefaultProject.NAME)
                        .securityClass("guarded")
                        .file(fileOf(DefaultProject.NAME))
                        .mirror(null)
                        .pending(pendingIn(DefaultProject.NAME))
                        .tasks(0)
                        .running(0)
                        .build());
        for (final String name : placed) {
            found.put(
                    name,
                    Summary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(fileOf(name))
                            .mirror(null)
                            .pending(pendingIn(name))
                            .tasks(0)
                            .running(0)
                            .build());
        }
        final Map<String, OrganizationProjects.HostRead> hosted = hosted(organization);
        final java.util.Set<String> untaken = new java.util.LinkedHashSet<>();
        hosted.values().stream()
                .filter(each -> each.placed() != null)
                .forEach(each -> untaken.add(each.project()));
        untaken.removeAll(placed);
        for (final String name : hosted.keySet()) {
            found.putIfAbsent(
                    name,
                    Summary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(null)
                            .mirror(null)
                            .pending(0)
                            .tasks(0)
                            .running(0)
                            .build());
        }
        for (final String name : mirroredNames()) {
            found.put(
                    name,
                    Summary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(fileOf(name))
                            .mirror(mirrorOf(name).toString())
                            .pending(pendingIn(name))
                            .tasks(0)
                            .running(0)
                            .build());
        }
        final Map<String, Map<String, int[]>> perRepository = new java.util.HashMap<>();
        for (final TaskInventory.Task task : new TaskInventory(context).tasks()) {
            if (task.project() == null) {
                continue;
            }
            count(perRepository, task);
            final Summary known = found.get(task.project());
            // A class recorded by a task wins over nothing, and the task count grows per task.
            found.put(
                    task.project(),
                    Summary.builder()
                            .name(task.project())
                            .securityClass(
                                    task.securityClass() == null && known != null
                                            ? known.securityClass()
                                            : task.securityClass())
                            .file(fileOf(task.project()))
                            .mirror(known == null ? null : known.mirror())
                            .pending(known == null ? pendingIn(task.project()) : known.pending())
                            .tasks((known == null ? 0 : known.tasks()) + 1)
                            .running(
                                    (known == null ? 0 : known.running())
                                            + (task.running() ? 1 : 0))
                            .build());
        }
        // A project whose file was recorded but that has neither a mirror nor a task: it ran once
        // and everything was removed. Still worth showing - the file is what an interface acts on.
        files.keySet().stream()
                .filter(name -> !found.containsKey(name))
                .forEach(
                        name ->
                                found.put(
                                        name,
                                        Summary.builder()
                                                .name(name)
                                                .securityClass(null)
                                                .file(fileOf(name))
                                                .mirror(null)
                                                .pending(pendingIn(name))
                                                .tasks(0)
                                                .running(0)
                                                .build()));

        // Asked once for every project rather than once per project: 'podman image exists' is a
        // subprocess, and this list is re-read after every task start and every approval.
        final java.util.Set<String> images = context.podman().poreloImages();
        // Read, never measured: measuring reaches the network, and this list is re-read after every
        // task start and every approval. What is read here was measured on a timer and carries the
        // moment it was taken.
        final UpstreamRecords upstream =
                new UpstreamRecords(context.paths().projects().upstreamRecords());
        final Map<String, Instant> used = lastUses();
        return found.values().stream()
                .sorted(java.util.Comparator.comparing(Summary::name))
                .map(row -> untaken.contains(row.name()) ? row.asCarried() : row)
                .map(
                        summary -> {
                            final boolean built = images.contains("porelo/" + summary.name());
                            final OrganizationProjects.HostRead read =
                                    hosted.computeIfAbsent(summary.name(), organization::readHost);
                            final OrganizationProjects.Placed host = read.placed();
                            final HostCentral.Status status =
                                    host == null
                                            ? null
                                            : new HostCentral(
                                                            centralFiles,
                                                            centralAttributes,
                                                            followProcesses)
                                                    .status(summary.name());
                            // The class of the file in force, which a new task starts with; a
                            // task's only where no file is read.
                            final ProjectRead file = readProject(summary.file());
                            return summary.classed(classOf(summary.file()))
                                    .prepared(
                                            built,
                                            readiness(
                                                    context,
                                                    summary.name(),
                                                    summary.file() == null
                                                            ? null
                                                            : java.nio.file.Path.of(summary.file()),
                                                    built))
                                    .behind(upstream.get(summary.name()))
                                    .fileError(file.error())
                                    .repositories(
                                            repositoriesOf(
                                                    summary,
                                                    file.project(),
                                                    upstream,
                                                    host,
                                                    perRepository.getOrDefault(
                                                            summary.name(), Map.of())))
                                    .lastUsed(
                                            used.containsKey(summary.name())
                                                    ? used.get(summary.name()).toString()
                                                    : "")
                                    .hostStatus(status)
                                    .hostFileError(read.error())
                                    .hostedHere(read.placed() != null || read.error() != null);
                        })
                .toList();
    }

    /**
     * The host projects this person knows, before a first start too. A single project's failed read
     * stays in its row. A person's own list that does not read names no host project here, and
     * every project of this machine is still listed: {@code porelo project list} is where it is
     * said.
     */
    private Map<String, OrganizationProjects.HostRead> hosted(
            final OrganizationProjects organization) {
        final Map<String, OrganizationProjects.HostRead> rows = new LinkedHashMap<>();
        try {
            for (final OrganizationProjects.HostRead each :
                    organization.hostedRows(System.getProperty("user.name"))) {
                rows.put(each.project(), each);
            }
        } catch (final IOException ex) {
            rows.clear();
        }
        return rows;
    }

    /** This account's projects, with the host's files read from where this inventory reads them. */
    private OrganizationProjects organization() {
        return new OrganizationProjects(
                context.paths().projects().organizationProjects(), hostFiles);
    }

    /**
     * Counts a task on its repository; one that names none works on the project's own, as a task
     * started before repositories were labelled did.
     */
    private static void count(
            final Map<String, Map<String, int[]>> perRepository, final TaskInventory.Task task) {
        final String project = java.util.Objects.requireNonNull(task.project(), "a task's project");
        final String repository =
                task.repository() == null || task.repository().isBlank()
                        ? project
                        : task.repository();
        final int[] counted =
                perRepository
                        .computeIfAbsent(project, ignored -> new java.util.HashMap<>())
                        .computeIfAbsent(repository, ignored -> new int[2]);
        counted[0]++;
        if (task.running()) {
            counted[1]++;
        }
    }

    /** Reads durable use without asking containers. */
    private Map<String, Instant> lastUses() {
        final Map<String, Instant> used = new LinkedHashMap<>();
        final Path tasks = context.paths().tasks().taskRecord("");
        if (!Files.isDirectory(tasks)) {
            return used;
        }
        try (Stream<Path> entries = Files.list(tasks)) {
            for (final Path state : entries.filter(Files::isDirectory).toList()) {
                final String project;
                try {
                    project = Sidecar.readFrom(state.resolve("sidecar.json")).project();
                } catch (IOException | RuntimeException ex) {
                    // An unreadable task must not hide use recorded by the others.
                    continue;
                }
                final TaskProfile profile = TaskProfile.readFrom(state);
                if (profile != null) {
                    recordUse(used, project, profile.startedAt());
                }
                final Path record =
                        new Mailbox(
                                        context.paths()
                                                .messaging()
                                                .mailbox(state.getFileName().toString()))
                                .record()
                                .resolve("log.jsonl");
                try (Stream<String> lines = Files.lines(record)) {
                    lines.forEach(line -> recordEventUse(used, project, line));
                } catch (IOException | java.io.UncheckedIOException ex) {
                    // A missing or unreadable mailbox does not erase the task's start.
                    continue;
                }
            }
        } catch (IOException | java.io.UncheckedIOException ex) {
            // A listing keeps whatever use could be read before a directory disappeared.
        }
        return used;
    }

    private static void recordEventUse(Map<String, Instant> used, String project, String line) {
        try {
            if (Json.parse(line) instanceof Map<?, ?> event
                    && event.get("at") instanceof String at) {
                recordUse(used, project, at);
            }
        } catch (RuntimeException ex) {
            // An incomplete append must not hide earlier complete events.
        }
    }

    private static void recordUse(Map<String, Instant> used, String project, String at) {
        try {
            used.merge(
                    project,
                    Instant.parse(at),
                    (before, after) -> before.isAfter(after) ? before : after);
        } catch (java.time.format.DateTimeParseException ex) {
            // Old or damaged records have no usable timestamp.
        }
    }

    /**
     * One repository of a project, and the state that belongs to it rather than to the project.
     *
     * <p><strong>A list of these rather than parallel lists.</strong> Four lists indexed together
     * drift the moment one of them is built from a different source, and the drift is silent - a
     * mirror reported against the wrong repository reads as an answer.
     *
     * @param name What {@code --repository} takes.
     * @param own Whether this is the project's own repository - where the project file and what the
     *     project is run by live. Reported rather than left to be worked out by comparing the name
     *     to the project's, which is a rule a reader would have to know.
     * @param upstream Where approved work goes, or "" when it has none. A repository without one is
     *     one whose work stays on this machine.
     * @param mirror The bare mirror on this machine, or "" when it has never been used.
     * @param pending How many pushes are waiting for review in that mirror.
     * @param behind How far this repository is from its upstream, as last measured.
     * @param egress Everything a task on it may reach, each saying which block granted it.
     * @param limits What a task on it may consume, and where each key came from.
     * @param agent The agent the project file names for it, or "" when it names none.
     * @param nickname The nickname the project file gives its agent, or "" when it gives none.
     * @param goesBy The name its agent goes by, filled here so a client derives nothing.
     * @param carriedHere Whether this host carries it, or {@code null} on a machine that is no host
     *     of the project, or whose host file does not read.
     * @param tasks How many tasks of the project work on it, running or stopped.
     * @param running How many of those are up.
     */
    public record RepositorySummary(
            String name,
            boolean own,
            String upstream,
            String mirror,
            int pending,
            org.fuin.porelo.gate.UpstreamDistance.Distance behind,
            List<Grant> egress,
            ResolvedLimits limits,
            String agent,
            String nickname,
            String goesBy,
            @Nullable Boolean carriedHere,
            int tasks,
            int running,
            @Nullable String hostState,
            @Nullable String hostWhy) {

        public RepositorySummary(
                String name,
                boolean own,
                String upstream,
                String mirror,
                int pending,
                org.fuin.porelo.gate.UpstreamDistance.Distance behind,
                List<Grant> egress,
                ResolvedLimits limits,
                String agent,
                String nickname,
                String goesBy,
                @Nullable Boolean carriedHere,
                int tasks,
                int running) {
            this(
                    name,
                    own,
                    upstream,
                    mirror,
                    pending,
                    behind,
                    egress,
                    limits,
                    agent,
                    nickname,
                    goesBy,
                    carriedHere,
                    tasks,
                    running,
                    null,
                    null);
        }

        RepositorySummary hostStatus(HostCentral.Status status) {
            final HostCentral.Progress progress =
                    own && status.permitsCarrying()
                            ? new HostCentral.Progress(
                                    status.state() == null ? "" : status.state(), status.why())
                            : status.repository(name);
            return new RepositorySummary(
                    name,
                    own,
                    upstream,
                    mirror,
                    pending,
                    behind,
                    egress,
                    limits,
                    agent,
                    nickname,
                    goesBy,
                    carriedHere == null
                            ? null
                            : carriedHere
                                    && (own
                                            ? status.permitsCarrying()
                                            : status.permitsRepository(name)),
                    tasks,
                    running,
                    progress.state().isEmpty() ? null : progress.state(),
                    progress.why());
        }

        /**
         * Constructor for a repository reported before its egress and limits were.
         *
         * @param name Repository name.
         * @param own Whether it is the project's own.
         * @param upstream Where approved work goes, or "".
         * @param mirror Its mirror, or "".
         * @param pending Pushes waiting for review.
         * @param behind Last measured distance from its upstream.
         */
        RepositorySummary(
                String name,
                boolean own,
                String upstream,
                String mirror,
                int pending,
                org.fuin.porelo.gate.UpstreamDistance.Distance behind) {
            this(
                    name,
                    own,
                    upstream,
                    mirror,
                    pending,
                    behind,
                    List.of(),
                    new ResolvedLimits("", "", 0, "", "", ""),
                    "",
                    "",
                    new org.fuin.porelo.core.project.Repository(name, null).goesBy(),
                    null,
                    0,
                    0);
        }

        /**
         * Returns this as plain values, for a caller that has to put it on a wire.
         *
         * @return The repository.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("own", own);
            map.put("upstream", upstream);
            map.put("mirror", mirror);
            map.put("pending", pending);
            // The same three fields the project carries, for the same reason: a bare number would
            // have to be shown as though it were current.
            map.put("behind", behind.behind());
            map.put(
                    "behindMeasured",
                    behind.measured() == null ? "" : behind.measured().toString());
            map.put("behindReason", behind.reason().name());
            map.put("behindDetail", behind.detail() == null ? "" : behind.detail());
            // Left out, never 0, where no host answered: 0 says nothing waits to reach central. And
            // left out where this host keeps no copy now, whatever it said while it did.
            final org.fuin.porelo.gate.UpstreamDistance.Central central = behind.central();
            if (central != null && Boolean.TRUE.equals(carriedHere)) {
                if (central.ahead() != null) {
                    map.put("ahead", central.ahead());
                }
                if (central.ahead() != null && central.aheadMeasured() != null) {
                    map.put("aheadMeasured", central.aheadMeasured().toString());
                }
                map.put("central", central.state());
                if (central.why() != null) {
                    map.put("centralWhy", central.why());
                }
            }
            // Left out off a host, where carrying has no meaning.
            if (carriedHere != null) {
                map.put("carriedHere", carriedHere);
            }
            if (hostState != null) map.put("hostState", hostState);
            if (hostWhy != null) map.put("hostWhy", hostWhy);
            map.put("tasks", tasks);
            map.put("running", running);
            map.put("egress", egress.stream().map(Grant::asMap).toList());
            map.put("limits", limits.asMap());
            map.put("agent", agent);
            map.put("nickname", nickname);
            map.put("goesBy", goesBy);
            return map;
        }
    }

    /** A project file as read: the project, or why it does not read. */
    private record ProjectRead(
            org.fuin.porelo.core.project.@Nullable Project project, @Nullable String error) {}

    /** Reads a project file once, so the reader's message is kept rather than dropped. */
    private static ProjectRead readProject(final @Nullable String file) {
        if (file == null) {
            return new ProjectRead(null, null);
        }
        try {
            return new ProjectRead(GateSupport.project(java.nio.file.Path.of(file)), null);
        } catch (final RuntimeException ex) {
            final String message = ex.getMessage();
            return new ProjectRead(
                    null,
                    message == null || message.isBlank() ? ex.getClass().getSimpleName() : message);
        }
    }

    /**
     * Returns the repositories a project names, its own first.
     *
     * @param summary The project, which may have no readable file.
     * @return The names, empty when the file cannot be read - which is not the same as a project
     *     with one repository, and is why an unreadable file yields nothing rather than a guess at
     *     the project's own name.
     */
    private List<RepositorySummary> repositoriesOf(
            final Summary summary,
            final org.fuin.porelo.core.project.@Nullable Project read,
            final UpstreamRecords upstream,
            final OrganizationProjects.@Nullable Placed host,
            final Map<String, int[]> counts) {
        if (summary.file() == null) {
            // A taken project whose file is gone lists none: empty says the file does not read.
            return summary.carried() && host != null
                    ? carriedBeforeTaken(summary.name(), host, counts)
                    : List.of();
        }
        if (read == null) {
            return List.of();
        }
        final org.fuin.porelo.core.project.Project project = read;
        final List<RepositorySummary> found = new java.util.ArrayList<>();
        for (final org.fuin.porelo.core.project.Repository repository : project.allRepositories()) {
            if (DefaultProject.is(project.name()) && repository.name().equals(project.name())) {
                // 'default' has no repository of its own: every model has one, and there it would
                // be a phantom with nowhere to send work, offered as if it were a place to start
                // one.
                continue;
            }
            final Path mirror = GateSupport.mirror(context, project, repository);
            final int[] counted = counts.getOrDefault(repository.name(), new int[2]);
            found.add(
                    new RepositorySummary(
                            repository.name(),
                            repository.name().equals(project.name()),
                            repository.upstream() == null ? "" : repository.upstream(),
                            MirrorFile.present(mirror) ? mirror.toString() : "",
                            pendingInMirror(mirror),
                            upstream.get(UpstreamRecords.key(project.name(), repository.name())),
                            grantsOf(project, repository),
                            limitsOf(project, repository),
                            repository.agent() == null ? "" : repository.agent(),
                            repository.nickname() == null ? "" : repository.nickname(),
                            repository.goesBy(),
                            carriedHere(project, repository, host),
                            counted[0],
                            counted[1]));
        }
        return List.copyOf(found);
    }

    /**
     * Says whether this host carries a repository, as {@link OrganizationProjects.Placed#carries}
     * says.
     *
     * @return The answer, or {@code null} where the host's file says nothing of the project.
     */
    private static @Nullable Boolean carriedHere(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final OrganizationProjects.@Nullable Placed host) {
        return host == null ? null : host.carries(project, repository);
    }

    /**
     * Returns the repositories a host's file names of a project not taken here yet: there is no
     * file to read them from, and nothing of them has been mirrored.
     */
    private static List<RepositorySummary> carriedBeforeTaken(
            final String project,
            final OrganizationProjects.Placed host,
            final Map<String, int[]> counts) {
        final List<RepositorySummary> rows = new java.util.ArrayList<>();
        for (final String name : host.repositories()) {
            final int[] counted = counts.getOrDefault(name, new int[2]);
            rows.add(
                    new RepositorySummary(
                            name,
                            name.equals(project),
                            "",
                            "",
                            0,
                            // Nothing is measured or asked before a take; a record there is
                            // an earlier take's, of a mirror that is gone.
                            org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked(),
                            List.of(),
                            new ResolvedLimits("", "", 0, "", "", ""),
                            "",
                            "",
                            new org.fuin.porelo.core.project.Repository(name, null).goesBy(),
                            true,
                            counted[0],
                            counted[1]));
        }
        return List.copyOf(rows);
    }

    /**
     * Returns everything a task on one repository may reach, each saying which block granted it.
     *
     * @param project The project.
     * @param repository One of its repositories.
     * @return The grants, the project's first.
     */
    private static List<Grant> grantsOf(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        // What a task may reach is the project's alone, whichever repository it works on.
        final List<Grant> grants = new java.util.ArrayList<>();
        for (final String set : project.egress().sets()) {
            grants.add(new Grant(set, "set", "project"));
        }
        for (final String domain : project.egress().domains()) {
            grants.add(new Grant(domain, "domain", "project"));
        }
        return List.copyOf(grants);
    }

    /**
     * Returns what a task on one repository may consume, and where each key came from.
     *
     * @param project The project.
     * @param repository One of its repositories.
     * @return The limits in force for it.
     */
    private static ResolvedLimits limitsOf(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        // What a task may consume is the project's alone, whichever repository it works on.
        final org.fuin.porelo.core.project.Limits limits = project.limits();
        return new ResolvedLimits(
                limits.memory() == null ? "" : limits.memory(),
                limits.cpus() == null ? "" : limits.cpus(),
                limits.pids(),
                "project",
                "project",
                "project");
    }

    /**
     * Counts what is waiting in one mirror.
     *
     * @param mirror The bare mirror, which need not exist.
     * @return How many pushes are waiting, zero when it cannot be asked.
     */
    private int pendingInMirror(Path mirror) {
        if (!MirrorFile.present(mirror)) {
            return 0;
        }
        try {
            return new GitGate(context.runner(), mirror, GateMode.GATEKEEPING, null)
                    .pending()
                    .size();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /**
     * One thing a repository may reach, and which block granted it.
     *
     * <p>One list with a source on each entry rather than two lists to subtract from one another: a
     * repository's grants are <em>added</em> to the project's, and a screen showing both halves
     * should not have to work out which is which.
     *
     * @param value The set name or the host.
     * @param kind {@code set} or {@code domain}.
     * @param from {@code project} or {@code repository}.
     */
    public record Grant(String value, String kind, String from) {

        /**
         * Returns this as plain values.
         *
         * @return The grant.
         */
        public Map<String, Object> asMap() {
            return Map.of("value", value, "kind", kind, "from", from);
        }
    }

    /**
     * What a task on one repository may consume, and where each key came from.
     *
     * <p>What a task may consume is the project's alone, so {@code memoryFrom} and its two siblings
     * say {@code project} - which covers both a value the project file wrote and Porelo's own
     * default, which this side cannot tell apart today.
     *
     * @param memory Value for the memory limit, or "" for no limit.
     * @param cpus Value for the CPU limit, or "" for no limit.
     * @param pids Process limit.
     * @param memoryFrom Which block the memory limit came from.
     * @param cpusFrom Which block the CPU limit came from.
     * @param pidsFrom Which block the process limit came from.
     */
    public record ResolvedLimits(
            String memory,
            String cpus,
            int pids,
            String memoryFrom,
            String cpusFrom,
            String pidsFrom) {

        /**
         * Returns this as plain values.
         *
         * @return The limits.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("memory", memory);
            map.put("cpus", cpus);
            map.put("pids", pids);
            map.put("memoryFrom", memoryFrom);
            map.put("cpusFrom", cpusFrom);
            map.put("pidsFrom", pidsFrom);
            return map;
        }
    }

    /** What an interface can say about a project's task image. */
    public enum Readiness {

        /** No image. The first task here spends minutes building before anything happens. */
        ABSENT,

        /** An image built from this project file as it stands. */
        READY,

        /**
         * An image built before the project file changed under it.
         *
         * <p>The state that could not be answered at all until the image began recording what it
         * was built from: work would start, run in something that was not what the file describes,
         * and nothing would say so.
         */
        STALE,

        /**
         * An image exists and does not say what it was built from.
         *
         * <p>Built by a Porelo that wrote no recipe label. Not stale - nothing here knows either
         * way - and reporting it as stale would send somebody rebuilding for no reason.
         */
        UNKNOWN
    }

    /**
     * Says what this project's image is, for a project whose file can still be read.
     *
     * @param context The machine.
     * @param name Project name.
     * @param file The project file, or {@code null} when it is not there any more.
     * @param exists Whether an image for it exists at all.
     * @return What an interface can say.
     */
    static Readiness readiness(
            PoreloContext context, String name, java.nio.file.@Nullable Path file, boolean exists) {
        if (!exists) {
            return Readiness.ABSENT;
        }
        if (file == null) {
            // The image is there and the file that would say whether it is current is not.
            return Readiness.UNKNOWN;
        }
        final java.util.Optional<String> recorded = context.podman().imageRecipe("porelo/" + name);
        if (recorded.isEmpty()) {
            return Readiness.UNKNOWN;
        }
        try {
            final org.fuin.porelo.core.project.Project project =
                    org.fuin.porelo.core.project.ProjectReader.read(file);
            return recorded.get()
                            .equals(
                                    org.fuin.porelo.runtime.Containerfile.fingerprint(
                                            project, context.limits()))
                    ? Readiness.READY
                    : Readiness.STALE;
        } catch (RuntimeException ex) {
            // A file that cannot be read cannot say the image is out of date.
            return Readiness.UNKNOWN;
        }
    }

    /**
     * Returns the path of a project's file, when there is one and it is still there.
     *
     * <p>Asked of {@link ProjectSource}, which is the single answer to where a project's file comes
     * from: a placed project's verified clone beats whatever a task last recorded, and a followed
     * project with nothing in force has no file at all rather than a stale one. A file that has
     * moved is reported as absent rather than as a path nothing can read - an interface that called
     * a gate method with it would be refused for a reason that looks like a bug in the daemon.
     */
    /**
     * A project file's class as the listing spells it; {@code null} when there is no file or it
     * cannot be read.
     */
    private static @Nullable String classOf(final @Nullable String file) {
        if (file == null) {
            return null;
        }
        try {
            return org.fuin.porelo.core.project.ProjectReader.read(java.nio.file.Path.of(file))
                    .securityClass()
                    .name()
                    .toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @Nullable
    private String fileOf(final String name) {
        final Path file = ProjectSource.resolve(context, name).file();
        return file == null ? null : file.toString();
    }

    private Path mirrorOf(String name) {
        return context.paths().xdg().data().resolve("mirrors").resolve(name + MIRROR_SUFFIX);
    }

    private List<String> mirroredNames() {
        final Path mirrors = context.paths().xdg().data().resolve("mirrors");
        if (!Files.isDirectory(mirrors)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(mirrors)) {
            final List<String> names = new ArrayList<>();
            entries.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(MIRROR_SUFFIX))
                    .forEach(
                            name ->
                                    names.add(
                                            name.substring(
                                                    0, name.length() - MIRROR_SUFFIX.length())));
            names.sort(String::compareTo);
            return List.copyOf(names);
        } catch (java.io.IOException ex) {
            return List.of();
        }
    }

    /**
     * Counts what is waiting for review in a project's mirror.
     *
     * <p>Asked of git rather than counted as files under {@code refs/}: a mirror that has been
     * packed keeps its refs in one file, and a loose-file count would report a queue as empty the
     * first time git tidied up. The gate is built straight from the mirror path, without a project
     * file, because this is exactly the case where there may not be one - and the mode does not
     * enter into listing what has arrived.
     */
    /**
     * Counts what is waiting for review across every repository of a project.
     *
     * <p><strong>Every mirror, not the project's own.</strong> A project is a unit of work over one
     * or more repositories, and each keeps its own mirror; counting only the first would report a
     * number that silently excludes repositories - worse than reporting none, because a number that
     * is there is read as the answer. Found by the interface, which asked whether this already
     * counted them all.
     *
     * @param name Project name.
     * @return How many pushes are waiting, across all of its mirrors.
     */
    private int pendingIn(String name) {
        int waiting = 0;
        for (final Path mirror : mirrorsOf(name)) {
            try {
                waiting +=
                        new GitGate(context.runner(), mirror, GateMode.GATEKEEPING, null)
                                .pending()
                                .size();
            } catch (RuntimeException ex) {
                // A directory that is not a repository, or a git that would not run. Neither is
                // worth failing a listing for, and neither is worth losing the other mirrors over.
                continue;
            }
        }
        return waiting;
    }

    /**
     * Returns every mirror a project has, its own repository's first.
     *
     * <p>Read from disk rather than from the project file, for the reason the deletion path reads
     * it that way: a mirror holds pushes nobody has reviewed, and it outlives the file that named
     * it.
     *
     * @param name Project name.
     * @return Existing bare mirrors, in a fixed order.
     */
    private List<Path> mirrorsOf(String name) {
        final Path mirrors = context.paths().xdg().data().resolve("mirrors");
        final List<Path> found = new java.util.ArrayList<>();
        final Path own = mirrorOf(name);
        if (Files.isDirectory(own)) {
            found.add(own);
        }
        final Path named = mirrors.resolve(name);
        if (Files.isDirectory(named)) {
            try (java.util.stream.Stream<Path> entries = Files.list(named)) {
                found.addAll(
                        entries.filter(Files::isDirectory)
                                .filter(path -> path.getFileName().toString().endsWith(".git"))
                                .sorted(java.util.Comparator.comparing(Path::toString))
                                .toList());
            } catch (java.io.IOException ex) {
                // The project's own mirror is still an answer, and a listing is not the place to
                // fail over a directory that cannot be read.
                return List.copyOf(found);
            }
        }
        return List.copyOf(found);
    }
}
