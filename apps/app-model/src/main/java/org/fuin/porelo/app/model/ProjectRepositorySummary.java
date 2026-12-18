package org.fuin.porelo.app.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.jspecify.annotations.Nullable;

/**
 * One repository of a project, and the state that belongs to it rather than to the project.
 *
 * <p><strong>A list of these rather than parallel lists.</strong> Four lists indexed together drift
 * the moment one of them is built from a different source, and the drift is silent - a mirror
 * reported against the wrong repository reads as an answer.
 *
 * @param name What {@code --repository} takes.
 * @param own Whether this is the project's own repository - where the project file and what the
 *     project is run by live. Reported rather than left to be worked out by comparing the name to
 *     the project's, which is a rule a reader would have to know.
 * @param upstream Where approved work goes, or "" when it has none. A repository without one is one
 *     whose work stays on this machine.
 * @param mirror The bare mirror on this machine, or "" when it has never been used.
 * @param pending How many pushes are waiting for review in that mirror.
 * @param behind How far this repository is from its upstream, as last measured.
 * @param egress Everything a task on it may reach, each saying which block granted it.
 * @param limits What a task on it may consume, and where each key came from.
 * @param agent The agent the project file names for it, or "" when it names none.
 * @param nickname The nickname the project file gives its agent, or "" when it gives none.
 * @param goesBy The name its agent goes by, filled here so a client derives nothing.
 * @param carriedHere Whether this host carries it, or {@code null} on a machine that is no host of
 *     the project, or whose host file does not read.
 * @param tasks How many tasks of the project work on it, running or stopped.
 * @param running How many of those are up.
 * @param hostState How far the host is with it, or {@code null}.
 * @param hostWhy Why, or {@code null}.
 * @param keptHere Whether it is a checkout Porelo made, offered on this machine alone.
 * @param subtrees The repositories such a checkout holds, or {@code null}.
 */
public record ProjectRepositorySummary(
        String name,
        boolean own,
        String upstream,
        String mirror,
        int pending,
        org.fuin.porelo.gate.UpstreamDistance.Distance behind,
        List<ProjectGrant> egress,
        ResolvedLimits limits,
        String agent,
        String nickname,
        String goesBy,
        @Nullable Boolean carriedHere,
        int tasks,
        int running,
        @Nullable String hostState,
        @Nullable String hostWhy,
        boolean keptHere,
        @Nullable List<SubtreeRow> subtrees) {

    public ProjectRepositorySummary(
            String name,
            boolean own,
            String upstream,
            String mirror,
            int pending,
            org.fuin.porelo.gate.UpstreamDistance.Distance behind,
            List<ProjectGrant> egress,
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
                null,
                false,
                null);
    }

    /**
     * This row for a checkout Porelo made for the project on this machine.
     *
     * @param holding The repositories it holds, or {@code null} when they cannot be read.
     */
    ProjectRepositorySummary madeHere(final @Nullable List<SubtreeRow> holding) {
        return new ProjectRepositorySummary(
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
                hostState,
                hostWhy,
                true,
                holding);
    }

    ProjectRepositorySummary hostStatus(HostCentral.Status status) {
        final HostCentral.Progress progress =
                own && status.permitsCarrying()
                        ? new HostCentral.Progress(
                                status.state() == null ? "" : status.state(), status.why())
                        : status.repository(name);
        return new ProjectRepositorySummary(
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
                progress.why(),
                keptHere,
                subtrees);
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
    ProjectRepositorySummary(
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
        map.put("behindMeasured", behind.measured() == null ? "" : behind.measured().toString());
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
        map.put("egress", egress.stream().map(ProjectGrant::asMap).toList());
        map.put("limits", limits.asMap());
        map.put("agent", agent);
        map.put("nickname", nickname);
        map.put("goesBy", goesBy);
        if (keptHere) map.put("keptHere", true);
        if (subtrees != null) {
            map.put("subtrees", subtrees.stream().map(SubtreeRow::asMap).toList());
        }
        return map;
    }
}
