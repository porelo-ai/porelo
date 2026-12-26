package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.SourceInputs;
import org.jspecify.annotations.Nullable;

/**
 * Offers a person to pull the sources that moved before a new task starts from their checkout.
 *
 * <p>A pull commits to the person's own branch, so it is asked with no as the default and never
 * taken by {@code --yes}. Where nobody can answer, the command is named and the start goes on.
 */
final class MovedSourcesOffer {

    private final MovedSources sources;

    private final Offer.Asker asker;

    private final PrintWriter said;

    /**
     * Creates it.
     *
     * @param sources Asks and pulls the sources.
     * @param asker Who answers, or {@link Offer.Asker#NOBODY}.
     * @param said Where it speaks.
     */
    MovedSourcesOffer(final MovedSources sources, final Offer.Asker asker, final PrintWriter said) {
        this.sources = sources;
        this.asker = asker;
        this.said = said;
    }

    /**
     * Says which sources moved, and pulls them when the person says yes.
     *
     * @param context The machine.
     * @param project The project; an offline one works on no source.
     * @param repository The repository the task works on.
     * @param base The branch the task starts from, or {@code null} when none is asked for.
     * @return Whether the start goes on; not when a pull the person asked for failed.
     */
    boolean goesOn(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable TaskBase base) {
        final Path checkout = base == null ? null : base.checkout();
        if (checkout == null || project.securityClass() == SecurityClass.OFFLINE) {
            return true;
        }
        final List<String> moved = sources.moved(context, checkout);
        if (moved.isEmpty()) {
            return true;
        }
        final String missing =
                moved.stream()
                                .map(each -> "'" + SourceInputs.shown(each) + "'")
                                .collect(Collectors.joining(", "))
                        + (moved.size() == 1
                                ? ": its source has newer commits than this checkout"
                                : ": their sources have newer commits than this checkout");
        final String path = checkout.toString();
        final String command =
                "porelo task subtrees pull"
                        // A path that cannot be shown whole would name another one.
                        + (SourceInputs.shown(path).equals(path)
                                ? " -C " + SourceInputs.word(path)
                                : "")
                        + moved.stream()
                                .map(each -> " " + SourceInputs.word(each))
                                .collect(Collectors.joining());
        final String upstream = repository.upstream();
        if (upstream != null && !RepositoryAddress.sameUpstream(upstream, checkout.toString())) {
            // The task starts from what the upstream holds, which a pull here does not change.
            say(missing + "; to start with them run " + command + " and push the branch first");
            return true;
        }
        final String answer = asker.ask(missing + ". Pull first, as a merge on your branch? [y/N]");
        if (answer == null) {
            say(missing + "; to start with them run " + command + " first");
            return true;
        }
        final String given = answer.strip().toLowerCase(java.util.Locale.ROOT);
        if (!given.equals("y") && !given.equals("yes")) {
            return true;
        }
        return sources.pull(context, checkout, moved, said);
    }

    private void say(final String line) {
        said.println(StartLines.PREFIX + line);
        said.flush();
    }
}
