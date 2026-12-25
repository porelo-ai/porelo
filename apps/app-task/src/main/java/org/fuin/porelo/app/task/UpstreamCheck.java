package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Whether an upstream can be read, asked before a start: what {@link UpstreamProbe#forStart} asks,
 * which may take over that it was read a moment ago.
 */
public final class UpstreamCheck {

    private UpstreamCheck() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** The question. */
    private record Upstream(String address) {

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Upstream";
        }
    }

    /**
     * Asks it.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param upstream The address, or {@code null} for the repository's own.
     * @param kept What was read before.
     * @return What is in the way, or {@code null}.
     */
    public static UpstreamProbe.@Nullable Finding of(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String upstream,
            final KeptAnswers.Reading kept) {
        final String address =
                upstream != null && !upstream.isBlank() ? upstream : repository.upstream();
        if (kept == KeptAnswers.Reading.NONE || address == null || address.isBlank()) {
            return UpstreamProbe.forStart(context, project, repository, upstream);
        }
        final TracedLending lending =
                new TracedLending(
                        GateSupport.credentials(context, project.name(), repository.name()));
        final Optional<?> refused =
                kept.of(
                        new Upstream(address),
                        Optional.class,
                        () -> {
                            // A repository this process stands in has settings of its own, which
                            // nothing kept accounts for. A local path is lent nothing, so it is
                            // never kept.
                            final UpstreamProbe.Finding found =
                                    UpstreamProbe.forStart(
                                            context,
                                            project,
                                            repository,
                                            address,
                                            lending,
                                            Path.of("/"));
                            return new KeptAnswers.Heard<>(
                                    Optional.ofNullable(found),
                                    found == null && lending.traced(address));
                        });
        return refused.map(UpstreamProbe.Finding.class::cast).orElse(null);
    }
}
