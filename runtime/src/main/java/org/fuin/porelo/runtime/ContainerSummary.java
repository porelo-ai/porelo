package org.fuin.porelo.runtime;

/**
 * What the container runtime reports about one task container.
 *
 * @param name Container name.
 * @param state Runtime's own words for the state, such as {@code Up 4 minutes} or {@code Created}.
 * @param since When the current state began, ISO-8601, or empty.
 * @param project Project from the container's label, or {@code null} if it carries none.
 * @param securityClass Security class from the container's label, or {@code null}.
 * @param task Logical task label, or {@code null} for a legacy container.
 * @param id Live container id, or {@code null} when the runtime did not report one.
 * @param runtime The word of the runtime it was made for, from its label, or {@code null} for the
 *     machine's own.
 */
public record ContainerSummary(
        String name,
        String state,
        String since,
        @org.jspecify.annotations.Nullable String project,
        @org.jspecify.annotations.Nullable String securityClass,
        @org.jspecify.annotations.Nullable String repository,
        @org.jspecify.annotations.Nullable String commit,
        @org.jspecify.annotations.Nullable String task,
        @org.jspecify.annotations.Nullable String id,
        @org.jspecify.annotations.Nullable String runtime) {

    /** A summary of a container of the machine's own runtime. */
    public ContainerSummary(
            String name,
            String state,
            String since,
            @org.jspecify.annotations.Nullable String project,
            @org.jspecify.annotations.Nullable String securityClass,
            @org.jspecify.annotations.Nullable String repository,
            @org.jspecify.annotations.Nullable String commit,
            @org.jspecify.annotations.Nullable String task,
            @org.jspecify.annotations.Nullable String id) {
        this(name, state, since, project, securityClass, repository, commit, task, id, null);
    }

    /** A summary from a runtime that did not yet report the logical task and live id. */
    public ContainerSummary(
            String name,
            String state,
            String since,
            @org.jspecify.annotations.Nullable String project,
            @org.jspecify.annotations.Nullable String securityClass,
            @org.jspecify.annotations.Nullable String repository,
            @org.jspecify.annotations.Nullable String commit) {
        this(name, state, since, project, securityClass, repository, commit, null, null);
    }

    /**
     * Constructor for a summary taken before the commit was labelled.
     *
     * @param name Container name.
     * @param state The runtime's own words.
     * @param since When it entered that state.
     * @param project Project name, or {@code null}.
     * @param securityClass Security class, or {@code null}.
     * @param repository Repository name, or {@code null}.
     */
    public ContainerSummary(
            String name,
            String state,
            String since,
            @org.jspecify.annotations.Nullable String project,
            @org.jspecify.annotations.Nullable String securityClass,
            @org.jspecify.annotations.Nullable String repository) {
        this(name, state, since, project, securityClass, repository, null);
    }

    /**
     * Constructor for a summary taken before the repository was labelled.
     *
     * @param name Container name.
     * @param state The runtime's own words.
     * @param since When it entered that state.
     * @param project Project name, or {@code null}.
     * @param securityClass Security class, or {@code null}.
     */
    public ContainerSummary(
            String name,
            String state,
            String since,
            @org.jspecify.annotations.Nullable String project,
            @org.jspecify.annotations.Nullable String securityClass) {
        this(name, state, since, project, securityClass, null, null);
    }

    /**
     * Constructor for a summary whose timestamps the runtime did not give.
     *
     * @param name Container name.
     * @param state The runtime's own words.
     */
    public ContainerSummary(String name, String state) {
        this(name, state, "", null, null);
    }

    /**
     * Constructor for a summary without labels, as a container created before they existed.
     *
     * @param name Container name.
     * @param state The runtime's own words.
     * @param since When the state began.
     */
    public ContainerSummary(String name, String state, String since) {
        this(name, state, since, null, null);
    }

    /**
     * Tells whether the container is running.
     *
     * <p>A container that was created and never started reports {@code Created}, which matters
     * here: that is the state a refused ruleset leaves behind, and it is not a running task.
     *
     * @return {@code true} if the runtime says it is up.
     */
    public boolean running() {
        return state.startsWith("Up");
    }

    /**
     * Returns when the current state began.
     *
     * <p>A timestamp rather than the runtime's own words. {@code state} is a phrase for a person -
     * "Up 4 minutes", "Exited (143) 2 seconds ago" - and nothing may parse it, which leaves "how
     * long has it been like this" answerable only by arithmetic on this.
     *
     * @return ISO-8601 instant, or empty when the runtime could not say.
     */
    public String since() {
        return since;
    }
}
