package org.fuin.porelo.gate.review;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.project.ToolRelease;
import org.jspecify.annotations.Nullable;

/**
 * The parts a task's start recorded, fixed for the task's life: its workspace, its equipment, its
 * actions, its judgments and what it may call of the project's services. The one class that reads a
 * part's value: every other part of Porelo asks a question here and names no kind, account or
 * right.
 *
 * @param workspace What the task sees and where it works.
 * @param readLanded The tasks whose landed work it also reads.
 * @param projectServices Whether it gets the project's credentials, package repositories, host
 *     services and egress, with credentials excluded without an agent.
 * @param rights What it may do at its place and through its endpoint, and its judgments.
 * @param noAgent Whether the task can never start an agent or receive an MCP endpoint.
 * @param grants What the task may call of each service, by the service's name, as its start took it
 *     from the project's file; one not named grants nothing.
 */
public record TaskParts(
        Workspace workspace,
        List<String> readLanded,
        boolean projectServices,
        Set<Right> rights,
        boolean noAgent,
        Map<String, ToolRelease> grants) {

    /**
     * Parts that grant nothing of a service.
     *
     * @param workspace What the task sees and where it works.
     * @param readLanded The tasks whose landed work it also reads.
     * @param projectServices Whether it gets the project's services.
     * @param rights Its rights.
     * @param noAgent Whether it can never start an agent.
     */
    public TaskParts(
            final Workspace workspace,
            final List<String> readLanded,
            final boolean projectServices,
            final Set<Right> rights,
            final boolean noAgent) {
        this(workspace, readLanded, projectServices, rights, noAgent, Map.of());
    }

    /** What a task sees and where it works. */
    public enum Workspace {
        /** Its own branch and a gate that takes its pushes. */
        OWN("own"),
        /** Another task's push or pull request, frozen at its head and read only. */
        FOREIGN("foreign"),
        /** One repository read only, with no gate. */
        READ_ONLY("readOnly"),
        /** Every repository of the project read only, with no gate. */
        ALL_REPOSITORIES("allRepositories"),
        /** An empty directory and no gate. */
        NONE("none");

        private final String word;

        Workspace(final String word) {
            this.word = word;
        }
    }

    /** Copies the lists, in a fixed order, so equal parts are equal records. */
    public TaskParts {
        Objects.requireNonNull(workspace, "workspace");
        readLanded = List.copyOf(readLanded);
        grants = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(grants));
        rights =
                rights.isEmpty()
                        ? Set.of()
                        : java.util.Collections.unmodifiableSet(EnumSet.copyOf(rights));
    }

    /**
     * Returns what a start naming no part gets: its own work, the project's services, push and
     * reply.
     *
     * @return The parts.
     */
    public static TaskParts ownWork() {
        return new TaskParts(
                Workspace.OWN, List.of(), true, Set.of(Right.PUSH, Right.REPLY), false);
    }

    /**
     * Returns the parts of a task that reads another task's work, frozen: none of the project's
     * services and the rights named.
     *
     * @param rights Its rights; a start there has no default.
     * @return The parts.
     */
    public static TaskParts anothersWork(final Collection<Right> rights) {
        return new TaskParts(Workspace.FOREIGN, List.of(), false, Set.copyOf(rights), false);
    }

    /**
     * Returns what a start without a gate gets when it names no part: the project's services and no
     * right, as it has no place to act at.
     *
     * @param allRepositories Whether it reads every repository of its project.
     * @param readOnly Whether it reads its one repository.
     * @return The parts: read only for one or all repositories, else no workspace.
     */
    public static TaskParts withoutGate(final boolean allRepositories, final boolean readOnly) {
        final Workspace kind =
                allRepositories
                        ? Workspace.ALL_REPOSITORIES
                        : readOnly ? Workspace.READ_ONLY : Workspace.NONE;
        return new TaskParts(kind, List.of(), true, Set.of(), false);
    }

    /**
     * Returns what a task's row shows for a task whose start recorded no parts, as one made by an
     * older Porelo: no workspace, no service and no right, which is what it is given.
     *
     * @return The parts.
     */
    public static TaskParts unrecorded() {
        return new TaskParts(Workspace.NONE, List.of(), false, Set.of(), false);
    }

    /**
     * Returns these parts reading other tasks' landed work.
     *
     * @param tasks The tasks.
     * @return A copy.
     */
    public TaskParts readingLanded(final List<String> tasks) {
        return new TaskParts(workspace, tasks, projectServices, rights, noAgent, grants);
    }

    /**
     * Returns these parts with other grants.
     *
     * @param taken What the task may call of each service.
     * @return A copy.
     */
    public TaskParts granted(final Map<String, ToolRelease> taken) {
        return new TaskParts(workspace, readLanded, projectServices, rights, noAgent, taken);
    }

    /**
     * What a start names of its task's parts, each member as given or {@code null} where the start
     * names none, beside the workspace it chooses with {@code noGate}, {@code readOnly} or {@code
     * allRepositories}. Named and absent differ: an absent member takes its default for the
     * workspace, a named one is taken as it is, an empty list of rights too.
     *
     * @param rights The rights named, or {@code null} when the start names none.
     * @param readLanded The tasks whose landed work it reads, or {@code null} when it names none.
     * @param projectServices Whether it asks for the project's services, or {@code null}.
     * @param noGate Whether it asks for no workspace.
     * @param readOnly Whether it asks to read its one repository.
     * @param allRepositories Whether it asks to read every repository of its project.
     * @param noAgent Whether the task starts without an agent and can never run one.
     * @param grants What it asks to call of each service, or {@code null} when it names none; an
     *     empty one asks for nothing.
     */
    public record Asked(
            @Nullable Set<Right> rights,
            @Nullable List<String> readLanded,
            @Nullable Boolean projectServices,
            boolean noGate,
            boolean readOnly,
            boolean allRepositories,
            boolean noAgent,
            @Nullable Map<String, ToolRelease> grants) {

        /**
         * A start that names no grant.
         *
         * @param rights The rights named, or {@code null}.
         * @param readLanded The tasks whose landed work it reads, or {@code null}.
         * @param projectServices Whether it asks for the project's services, or {@code null}.
         * @param noGate Whether it asks for no workspace.
         * @param readOnly Whether it asks to read its one repository.
         * @param allRepositories Whether it asks to read every repository of its project.
         * @param noAgent Whether the task starts without an agent.
         */
        public Asked(
                final @Nullable Set<Right> rights,
                final @Nullable List<String> readLanded,
                final @Nullable Boolean projectServices,
                final boolean noGate,
                final boolean readOnly,
                final boolean allRepositories,
                final boolean noAgent) {
            this(
                    rights,
                    readLanded,
                    projectServices,
                    noGate,
                    readOnly,
                    allRepositories,
                    noAgent,
                    null);
        }

        /** Copies the lists. */
        public Asked {
            rights =
                    rights == null
                            ? null
                            : rights.isEmpty()
                                    ? Set.of()
                                    : java.util.Collections.unmodifiableSet(EnumSet.copyOf(rights));
            readLanded =
                    readLanded == null
                            ? null
                            : List.copyOf(new java.util.LinkedHashSet<>(readLanded));
            grants =
                    grants == null
                            ? null
                            : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(grants));
        }

        /**
         * A start that names no part and chooses its own work.
         *
         * @return It.
         */
        public static Asked nothing() {
            return new Asked(null, null, null, false, false, false, false);
        }

        /**
         * Whether the task works through a gate: not with {@code noGate}, {@code readOnly} or
         * {@code allRepositories}.
         *
         * @return True for a start whose workspace may be its own work or another task's.
         */
        public boolean gated() {
            return !noGate && !readOnly && !allRepositories;
        }

        /**
         * Whether the start names any of the parts.
         *
         * @return False for a start that names none.
         */
        public boolean namesAny() {
            return rights != null
                    || readLanded != null
                    || projectServices != null
                    || noAgent
                    || grants != null;
        }

        /**
         * Returns the parts of a start at its own work: absent rights are push and reply, absent
         * services are on.
         *
         * @return The parts.
         */
        public TaskParts atOwnWork() {
            return parts(Workspace.OWN, Set.of(Right.PUSH, Right.REPLY), true);
        }

        /**
         * Returns the parts of a start at another task's work, for a start that names its rights:
         * services default on only without an agent or any right.
         *
         * @return The parts.
         * @throws IllegalStateException When the start names no rights: that start is refused
         *     ({@link #namesNoRights()}) and has no parts.
         */
        public TaskParts atAnothersWork() {
            if (rights == null) {
                throw new IllegalStateException("a start at another task's work names its rights");
            }
            return parts(Workspace.FOREIGN, Set.of(), noAgent && rights.isEmpty());
        }

        /**
         * Returns the rule a start at another task's work breaks when it names no rights: it has no
         * default.
         *
         * @return The broken rule, or empty when the start names its rights.
         */
        public Optional<Broken> namesNoRights() {
            return rights == null
                    ? Optional.of(new Broken("foreignWorkNamesNoRights", "rights"))
                    : Optional.empty();
        }

        /**
         * Returns the parts of a start without a gate: read only on one or every repository, or no
         * workspace. Absent rights are none, absent services are on.
         *
         * @return The parts.
         */
        public TaskParts withoutGate() {
            return parts(
                    allRepositories
                            ? Workspace.ALL_REPOSITORIES
                            : readOnly ? Workspace.READ_ONLY : Workspace.NONE,
                    Set.of(),
                    true);
        }

        /**
         * Whether a start that brings a task back names other parts than the task recorded; a
         * member it does not name keeps the recorded one.
         *
         * @param recorded The parts the task recorded.
         * @return True when a named member differs from the recorded one.
         */
        public boolean changes(final TaskParts recorded) {
            return rights != null && !rights.equals(recorded.rights)
                    || readLanded != null && !readLanded.equals(recorded.readLanded)
                    || projectServices != null
                            && projectServices.booleanValue() != recorded.projectServices
                    || noAgent && !recorded.noAgent
                    || grants != null && !grants.equals(recorded.grants);
        }

        private TaskParts parts(
                final Workspace workspace,
                final Set<Right> byDefault,
                final boolean servicesByDefault) {
            return new TaskParts(
                    workspace,
                    readLanded == null ? List.of() : readLanded,
                    projectServices == null ? servicesByDefault : projectServices.booleanValue(),
                    rights == null ? byDefault : rights,
                    noAgent,
                    grants == null ? Map.of() : grants);
        }
    }

    /**
     * Returns the rights a start counts with: those it names, else those an existing task recorded.
     *
     * @param named The rights the start names, or {@code null}.
     * @param recorded What the task recorded, or {@code null} for a new one.
     * @return The rights; none when neither says any.
     */
    public static Set<Right> counted(
            final @Nullable Set<Right> named, final @Nullable TaskParts recorded) {
        return named != null ? named : recorded == null ? Set.of() : recorded.rights;
    }

    /**
     * Whether the task holds a right.
     *
     * @param right The right.
     * @return True when its start recorded it.
     */
    public boolean holds(final Right right) {
        return rights.contains(right);
    }

    /**
     * Whether the task's workspace is its own work: its branch and a gate that can take pushes.
     *
     * @return True for own work.
     */
    public boolean worksOnItsOwn() {
        return workspace == Workspace.OWN;
    }

    /**
     * Whether the task's workspace is another task's work, frozen at its head and read only: work
     * nobody has reviewed. Project services go with it only without an agent or any right.
     *
     * @return True for another task's work.
     */
    public boolean readsAnothersWork() {
        return workspace == Workspace.FOREIGN;
    }

    /**
     * Whether the task has a gate at all: its own, or one that serves the frozen work it reads.
     *
     * @return False for a task that only reads landed work or has no workspace.
     */
    public boolean gated() {
        return workspace == Workspace.OWN || workspace == Workspace.FOREIGN;
    }

    /**
     * Returns the rule of Porelo's own these parts break, whatever a start asks.
     *
     * @return The broken rule with the part that breaks it, or empty when they break none.
     */
    public Optional<Broken> broken() {
        return broken(false);
    }

    /**
     * Returns the rule of Porelo's own these parts break, whatever a start asks.
     *
     * @param changesTaken Whether the task's gate takes changes on top of another's work: one that
     *     serves that work alone, from a repository of its own, and hands the task's commits over
     *     to wait. The right to push is then no way out; every other limit holds as without it.
     * @return The broken rule with the part that breaks it, or empty when they break none.
     */
    public Optional<Broken> broken(final boolean changesTaken) {
        // A judgment beside push is named as such wherever it is asked, another task's work too.
        if (holds(Right.REJECT) && holds(Right.PUSH)) {
            return Optional.of(new Broken("rejectWithPush", Right.PUSH.word()));
        }
        if (readsAnothersWork() && projectServices && !(noAgent && rights.isEmpty())) {
            return Optional.of(new Broken("foreignWorkLeadsOut", "projectServices"));
        }
        final boolean changes = changesTaken && readsAnothersWork();
        if (readsAnothersWork() && holds(Right.PUSH) && !changes) {
            return Optional.of(new Broken("foreignWorkLeadsOut", Right.PUSH.word()));
        }
        if (readsAnothersWork() && !grants.isEmpty()) {
            return Optional.of(new Broken("foreignWorkLeadsOut", GRANTS));
        }
        // Another task's waiting push is a reject's only place: own work, landed work, all
        // repositories and no workspace have none it could discard.
        if (holds(Right.REJECT) && !readsAnothersWork()) {
            return Optional.of(new Broken("rejectOverOwnWork", workspace.word));
        }
        if (holds(Right.PUSH) && !worksOnItsOwn() && !changes) {
            return Optional.of(new Broken("pushWithoutOwnWork", workspace.word));
        }
        return Optional.empty();
    }

    /**
     * One of Porelo's own start rules, broken.
     *
     * @param rule The rule's name, as the contract's {@code StartRuleBroken} gives it.
     * @param detail The part that breaks it.
     */
    public record Broken(String rule, String detail) {

        /** Constructor. */
        public Broken {
            Objects.requireNonNull(rule, "rule");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * Returns the parts as a task's record keeps them.
     *
     * @return The document.
     */
    public Map<String, Object> document() {
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("workspace", workspace.word);
        document.put("readLanded", readLanded);
        document.put("projectServices", Boolean.valueOf(projectServices));
        document.put("noAgent", Boolean.valueOf(noAgent));
        document.put("rights", rights.stream().map(Right::word).toList());
        final List<Map<String, Object>> granted = new ArrayList<>();
        grants.forEach(
                (service, grant) -> {
                    final Map<String, Object> each = new LinkedHashMap<>();
                    each.put(SERVICE, service);
                    each.putAll(grant.document());
                    granted.add(each);
                });
        document.put(GRANTS, granted);
        return document;
    }

    /**
     * Reads the parts a task's record keeps.
     *
     * @param kept What the record holds under its parts.
     * @return The parts; an older record without {@code noAgent} reads it as false and one without
     *     {@code toolGrants} as granting nothing, and a member {@code writeAs} an older record
     *     keeps is ignored.
     * @throws IllegalArgumentException When it is no parts' document: a member is missing, of
     *     another shape, or a word no start records. Never read as any default.
     */
    public static TaskParts of(final Object kept) {
        if (!(kept instanceof Map<?, ?> document)
                || !(document.get("workspace") instanceof String kind)
                || !(document.get("readLanded") instanceof List<?> landed)
                || !(document.get("projectServices") instanceof Boolean services)
                || !(document.get("rights") instanceof List<?> held)) {
            throw new IllegalArgumentException("no record of a task's parts");
        }
        if (document.containsKey("noAgent") && !(document.get("noAgent") instanceof Boolean)) {
            throw new IllegalArgumentException("no boolean for noAgent in a task's parts");
        }
        final List<String> tasks = new ArrayList<>();
        for (final Object each : landed) {
            if (!(each instanceof String task)) {
                throw new IllegalArgumentException("no task's name among the landed work read");
            }
            tasks.add(task);
        }
        final Set<Right> rights = EnumSet.noneOf(Right.class);
        for (final Object each : held) {
            rights.add(
                    Right.named(String.valueOf(each))
                            .orElseThrow(() -> new IllegalArgumentException("no right: " + each)));
        }
        return new TaskParts(
                workspace(kind),
                tasks,
                services.booleanValue(),
                rights,
                Boolean.TRUE.equals(document.get("noAgent")),
                grants(document));
    }

    /** The member that holds the grants, as the contract names it. */
    private static final String GRANTS = "toolGrants";

    private static final String SERVICE = "service";

    private static Map<String, ToolRelease> grants(final Map<?, ?> document) {
        if (!document.containsKey(GRANTS)) {
            return Map.of();
        }
        if (!(document.get(GRANTS) instanceof List<?> kept)) {
            throw new IllegalArgumentException("no list of grants in a task's parts");
        }
        final Map<String, ToolRelease> grants = new LinkedHashMap<>();
        for (final Object each : kept) {
            if (!(each instanceof Map<?, ?> grant)
                    || !(grant.get(SERVICE) instanceof String service)) {
                throw new IllegalArgumentException("a grant names no service");
            }
            final Map<Object, Object> members = new LinkedHashMap<>(grant);
            members.remove(SERVICE);
            if (grants.put(service, ToolRelease.of(members)) != null) {
                throw new IllegalArgumentException("two grants for one service");
            }
        }
        return grants;
    }

    private static Workspace workspace(final String word) {
        for (final Workspace each : Workspace.values()) {
            if (each.word.equals(word)) {
                return each;
            }
        }
        throw new IllegalArgumentException("no workspace: " + word);
    }

    /** The rule a task's start breaks when it asks more than the task that starts it holds. */
    public static final String EXCEEDS_PARENT = "exceedsParent";

    /**
     * Returns the first part in which a task started by another gets more than that task holds: a
     * child sees, reaches and may do at most what its parent does.
     *
     * <p>Its workspace is its parent's, none, or, under a parent at its own work or one that reads
     * every repository, one that reads one repository; never another task's work under a parent
     * that does not read it, and never every repository under a parent that does not. The project's
     * services only where the parent has them; its rights, the landed work it reads and what it may
     * call of each service each a part of the parent's.
     *
     * @param parent The parts of the task that starts it.
     * @return {@link #EXCEEDS_PARENT} with the part and its value, or empty when these parts are
     *     within the parent's.
     */
    public Optional<Broken> exceeds(final TaskParts parent) {
        if (!within(workspace, parent.workspace)) {
            return Optional.of(new Broken(EXCEEDS_PARENT, "workspace " + workspace.word));
        }
        if (projectServices && !parent.projectServices) {
            return Optional.of(new Broken(EXCEEDS_PARENT, "projectServices"));
        }
        for (final Right right : rights) {
            if (!parent.rights.contains(right)) {
                return Optional.of(new Broken(EXCEEDS_PARENT, "rights " + right.word()));
            }
        }
        for (final String task : readLanded) {
            if (!parent.readLanded.contains(task)) {
                return Optional.of(new Broken(EXCEEDS_PARENT, "readLanded " + task));
            }
        }
        for (final Map.Entry<String, ToolRelease> grant : grants.entrySet()) {
            final Optional<String> more =
                    parent.grants
                            .getOrDefault(grant.getKey(), ToolRelease.NOTHING)
                            .beyond(grant.getValue());
            if (more.isPresent()) {
                return Optional.of(
                        new Broken(
                                EXCEEDS_PARENT, "toolGrants " + grant.getKey() + " " + more.get()));
            }
        }
        return Optional.empty();
    }

    /** Whether a child's workspace shows at most what its parent's does. */
    private static boolean within(final Workspace child, final Workspace parent) {
        if (child == parent || child == Workspace.NONE) {
            return true;
        }
        return switch (parent) {
            case OWN, ALL_REPOSITORIES -> child == Workspace.READ_ONLY;
            case FOREIGN, READ_ONLY, NONE -> false;
        };
    }
}
