package org.fuin.porelo.app.project;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.LocalGit;
import org.fuin.porelo.app.model.RepositoryAddress;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.gate.LocalRepository;
import org.jspecify.annotations.Nullable;

/**
 * Adds a repository to 'default' and takes over where its checkout's subtrees come from, so that a
 * person confirms an address once.
 *
 * <p>Only what this account keeps for the checkout is taken, and only for a checkout of the
 * repository added: an address its remotes suggest stays a suggestion.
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
     */
    public record Parts(
            DefaultProject project,
            SubtreeSources sources,
            UnaryOperator<@Nullable Path> topLevel,
            Function<Path, String> origin,
            Function<DefaultProject.Entry, Path> place) {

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
                    checkout -> {
                        final CommandResult origin =
                                context.runner().run(LocalGit.origin(checkout));
                        return origin.successful()
                                ? RepositoryAddress.withoutCredential(
                                        origin.standardOutput().strip())
                                : "";
                    },
                    entry -> SubtreeSources.place(context, entry));
        }
    }

    /** The checkout named is one of another repository. */
    public static final class NotThatCheckout extends Exception {

        private static final long serialVersionUID = 1L;

        private final String checkout;

        private final String origin;

        NotThatCheckout(final Path checkout, final String origin) {
            super(checkout + " is no checkout of the repository added");
            this.checkout = checkout.toString();
            this.origin = origin;
        }

        /**
         * Returns the checkout.
         *
         * @return Its path.
         */
        public String checkout() {
            return checkout;
        }

        /**
         * Returns where the checkout is from.
         *
         * @return Its own address without a credential, or "".
         */
        public String origin() {
            return origin;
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
     * Adds the repository, or finds the entry already there, and takes over what is kept.
     *
     * @param upstream The repository's address, which git takes as an argument.
     * @param name The name it gets in 'default', or {@code null} to name it after its address.
     * @param named An absolute path in the checkout whose kept subtree addresses are taken over, or
     *     {@code null}.
     * @return The entry.
     * @throws DefaultProject.Refused As {@link DefaultProject#add(String, String, String)} says.
     * @throws Subtrees.NoSuchCheckout When the path is in no checkout; nothing is added then.
     * @throws NotThatCheckout When it is a checkout of another repository; nothing is added then.
     * @throws SubtreeSources.Unusable When the record of kept addresses cannot be read or written.
     */
    public DefaultProject.Entry add(
            final String upstream, final @Nullable String name, final @Nullable Path named)
            throws DefaultProject.Refused, Subtrees.NoSuchCheckout, NotThatCheckout {
        if (named == null) {
            return parts.project().add(upstream, name, "");
        }
        final Path checkout = parts.topLevel().apply(named);
        if (checkout == null) {
            throw new Subtrees.NoSuchCheckout(named, named + " is in no git checkout");
        }
        final String origin = parts.origin().apply(checkout);
        if (!RepositoryAddress.same(checkout.toString(), upstream)
                && !RepositoryAddress.same(origin, upstream)) {
            throw new NotThatCheckout(checkout, origin);
        }
        // Before the entry is made: a record that does not read stops the call with nothing added.
        parts.sources().all(checkout);
        final DefaultProject.Entry entry = parts.project().add(upstream, name, "");
        parts.sources().takeOver(checkout, parts.place().apply(entry));
        return entry;
    }
}
