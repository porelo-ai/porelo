package org.fuin.porelo.app.project;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.core.process.LocalRepository;
import org.jspecify.annotations.Nullable;

/**
 * Adds a repository to 'default' and takes over where its checkout's subtrees come from, so that a
 * person confirms an address once.
 *
 * <p>Only what this account keeps for the checkout is taken: an address its remotes suggest stays a
 * suggestion.
 */
public final class DefaultAddition {

    /**
     * What it takes from the machine.
     *
     * @param project The built-in project.
     * @param sources Where addresses are kept.
     * @param topLevel The top level of the checkout a path lies in, or {@code null}.
     * @param origin A checkout's own address, or "".
     * @param place Where an entry's sources are kept.
     * @param committed Whether a checkout holds a commit.
     */
    public record Parts(
            DefaultProject project,
            SubtreeSources sources,
            UnaryOperator<@Nullable Path> topLevel,
            Function<Path, String> origin,
            Function<DefaultProject.Entry, Path> place,
            Predicate<Path> committed) {

        /**
         * Returns the real ones.
         *
         * @param context The machine.
         * @return The parts.
         */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    new DefaultProject(context),
                    new SubtreeSources(context),
                    path ->
                            path == null || !Files.isDirectory(path)
                                    ? null
                                    : LocalRepository.topLevel(context.runner(), path),
                    checkout -> LocalGit.plain(LocalGit.origin(context.runner(), checkout)),
                    entry -> SubtreeSources.place(context, entry),
                    checkout -> WorkOrigin.committed(context, checkout));
        }
    }

    /** A checkout without a commit has no history a task could start from. */
    public static final class NoCommit extends Exception {

        private static final long serialVersionUID = 1L;

        NoCommit(final Path checkout) {
            super(checkout + " holds no commit yet");
        }
    }

    private final Parts parts;

    /**
     * Creates it.
     *
     * @param parts What it takes from the machine.
     */
    public DefaultAddition(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Adds a repository by its address: its work comes from there and goes there.
     *
     * @param upstream Its address.
     * @param name What to call it, or {@code null} for a name of Porelo's choosing.
     * @return The entry, or the one already there.
     * @throws DefaultProject.Refused When it cannot be added.
     */
    public DefaultProject.Entry add(final String upstream, final @Nullable String name)
            throws DefaultProject.Refused {
        return parts.project().add(upstream, name, "");
    }

    /**
     * Adds a checkout, as a start in it does: its history comes from it and approved work goes back
     * into it. What it keeps for its subtrees is taken over.
     *
     * @param named A folder of the checkout.
     * @param name What to call it, or {@code null} for a name of Porelo's choosing.
     * @return The entry, or the one already there.
     * @throws DefaultProject.Refused When it cannot be added.
     * @throws Subtrees.NoSuchCheckout When the folder is in no checkout.
     * @throws NoCommit When it holds no commit yet.
     */
    public DefaultProject.Entry addCheckout(final Path named, final @Nullable String name)
            throws DefaultProject.Refused, Subtrees.NoSuchCheckout, NoCommit {
        final Path checkout = parts.topLevel().apply(named);
        if (checkout == null) {
            throw new Subtrees.NoSuchCheckout(named, named + " is in no git checkout");
        }
        if (!parts.committed().test(checkout)) {
            throw new NoCommit(checkout);
        }
        final String origin;
        try {
            origin = parts.origin().apply(checkout);
        } catch (final UnclearAddress ex) {
            throw new DefaultProject.Refused(String.valueOf(ex.getMessage()));
        }
        // Before the entry is made: a record that does not read stops the call with nothing added.
        parts.sources().all(checkout);
        final DefaultProject.Entry entry =
                parts.project().add(checkout.toString(), name, checkout.toString(), origin);
        parts.sources().takeOver(checkout, parts.place().apply(entry));
        return entry;
    }
}
