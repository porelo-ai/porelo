package org.fuin.porelo.app.model;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * What a machine that runs tasks does with the built-in project beside reading and filling it: it
 * takes a repository out with its keys and sources, and says whether one has settings already.
 */
public final class DefaultProjectUpkeep {

    /** What is forgotten with a repository, and what says that one is configured. */
    public record Parts(
            BiFunction<Project, String, List<LeftDeployKeys.Key>> forgetKeys,
            Predicate<DefaultProject.Entry> configured,
            Consumer<DefaultProject.Entry> forgetSources) {

        /** Requires each dependency at the composition boundary without reading it. */
        public Parts {
            Objects.requireNonNull(forgetKeys, "forgetKeys");
            Objects.requireNonNull(configured, "configured");
            Objects.requireNonNull(forgetSources, "forgetSources");
        }

        /** Composes the actions for a machine. */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    (project, repository) -> LeftDeployKeys.forget(context, project, repository),
                    entry ->
                            !RepositoryOwnSettings.ownFiles(context, entry).isEmpty()
                                    || WorkOrigin.placedNaming(context, entry.upstream()) != null,
                    entry ->
                            new SubtreeSources(context)
                                    .forgetAll(SubtreeSources.place(context, entry)));
        }
    }

    private final DefaultProject project;

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param context This machine.
     */
    public DefaultProjectUpkeep(final PoreloContext context) {
        this(new DefaultProject(context), Parts.of(context));
    }

    /** Creates the upkeep of a project from its actions. */
    public DefaultProjectUpkeep(final DefaultProject project, final Parts parts) {
        this.project = project;
        this.parts = parts;
    }

    /**
     * Takes a repository out. The mirror of its work stays, so nothing reviewed or waiting is lost
     * by it; this machine's deploy key for it goes, and is answered, so whoever registered it at
     * the forge removes it there. Where its subtrees come from is forgotten too.
     *
     * @param name The repository.
     * @return The deploy keys forgotten, or {@code null} when it was not there.
     */
    public @Nullable List<LeftDeployKeys.Key> remove(final String name) {
        return project.remove(name, parts.forgetSources(), parts.forgetKeys());
    }

    /**
     * Returns whether a proposal is still to be offered for a repository: {@link
     * DefaultProject.Proposal#CONFIGURED} when it has a {@code porelo.yml} or {@code .porelo.yml}
     * where its image reads them ({@link RepositoryOwnSettings#ownFiles}), or a placed project
     * names it; else what is recorded.
     *
     * @param entry The repository.
     * @return Its state, worked out now.
     */
    public DefaultProject.Proposal proposal(final DefaultProject.Entry entry) {
        if (parts.configured().test(entry)) {
            return DefaultProject.Proposal.CONFIGURED;
        }
        return entry.proposal();
    }
}
