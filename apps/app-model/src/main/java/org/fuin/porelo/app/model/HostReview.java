package org.fuin.porelo.app.model;

import java.nio.file.Path;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.ReviewAdapter;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * The two review calls the host's forge is asked, through its adapter: one page of a repository's
 * pull requests and the opening of one. A call is made on a review started for it and closed after.
 */
public interface HostReview extends AutoCloseable {

    /**
     * Asks for one page of a repository's pull requests in one state.
     *
     * @param access The forge's instance and the token lent for this call.
     * @param upstream The repository's git address on the instance.
     * @param state Which pull requests.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page.
     */
    PullRequestPage page(
            ForgeAccess access, String upstream, ReviewFacts.State state, @Nullable String cursor);

    /**
     * Opens a pull request from a branch, or answers the one already open from it.
     *
     * @param access The forge's instance and the token lent for this call.
     * @param upstream The repository's git address on the instance.
     * @param branch The branch.
     * @param title Its title.
     * @param body Its description.
     * @return The pull request.
     */
    PullRequest open(ForgeAccess access, String upstream, String branch, String title, String body);

    /**
     * Returns what the adapter says of itself: its name, and what it declares of its forge.
     *
     * @return The description.
     */
    AdapterDescription description();

    @Override
    void close();

    /**
     * Returns how the host forge's installed adapter is started for one call.
     *
     * @param context The machine.
     * @param forgeConf The host's forge settings, which name it.
     * @return A started adapter each time.
     */
    static Supplier<HostReview> installed(final PoreloContext context, final Path forgeConf) {
        return () ->
                new Installed(
                        ReviewAdapter.started(context, HostForgeSettings.adapterOf(forgeConf)));
    }

    /** The installed adapter's review service. */
    record Installed(InstalledReviewReader reader) implements HostReview {

        @Override
        public PullRequestPage page(
                final ForgeAccess access,
                final String upstream,
                final ReviewFacts.State state,
                final @Nullable String cursor) {
            return reader.pullRequests(access, upstream, state, null, cursor);
        }

        @Override
        public PullRequest open(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final String title,
                final String body) {
            return reader.open(access, upstream, branch, title, null, body);
        }

        @Override
        public AdapterDescription description() {
            return reader.description();
        }

        @Override
        public void close() {
            reader.close();
        }
    }
}
