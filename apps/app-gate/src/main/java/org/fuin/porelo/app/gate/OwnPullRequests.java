package org.fuin.porelo.app.gate;

import java.io.Serial;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.ReviewNeed;

/**
 * Finds an author's own pull request: the one open from its branch, asked of the forge's adapter at
 * each start with the forge's read credential lent for that call alone. Nothing of it is kept.
 */
public final class OwnPullRequests {

    private final Adapter adapter;

    private final Credentials credentials;

    /**
     * Constructor.
     *
     * @param adapter Asks a forge's adapter for the pull request open from a branch.
     * @param credentials Lends the token answering a review need for one call.
     */
    public OwnPullRequests(final Adapter adapter, final Credentials credentials) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
    }

    /**
     * Returns this machine's: its installed adapters and its vault.
     *
     * @param context The machine.
     * @return Them.
     */
    public static OwnPullRequests of(final PoreloContext context) {
        return new OwnPullRequests(Adapter.of(context), Credentials.of(context));
    }

    /**
     * Asks a forge adapter for the pull request open from a branch.
     *
     * <p>A stand-in answers fixed addresses.
     */
    @FunctionalInterface
    public interface Adapter {

        /**
         * Asks for the open pull request from a branch; none is opened.
         *
         * @param name The adapter's name, as the forge's entry names it.
         * @param api The address of the instance the credential was answered for, which the adapter
         *     derives its API from; never empty, so the token reaches no other host.
         * @param credential The forge's read credential, lent for this call.
         * @param upstream The repository, as the project file names it.
         * @param branch The branch.
         * @return Its address as the adapter answered it, or empty when none is open.
         * @throws PlaceUnreadable When the adapter or the forge does not answer.
         */
        Optional<String> pullRequestOf(
                String name, String api, ForgeCredential credential, String upstream, String branch)
                throws PlaceUnreadable;

        /**
         * Returns the adapters installed on this machine, each started for one question.
         *
         * @param context The machine.
         * @return Them.
         */
        static Adapter of(final PoreloContext context) {
            return (name, api, credential, upstream, branch) -> {
                try (ReviewAdapter adapter = ReviewAdapter.open(context, name)) {
                    return adapter.ask(
                            credential,
                            "which pull request is open from " + branch,
                            reader ->
                                    Optional.ofNullable(
                                                    reader.pullRequestOf(
                                                            new ForgeAccess(
                                                                    api, credential.token()),
                                                            upstream,
                                                            branch,
                                                            null))
                                            .map(FoundPullRequest::url));
                }
            };
        }
    }

    /**
     * Lends the token answering a review need for one call.
     *
     * <p>A stand-in answers a fixed credential.
     */
    @FunctionalInterface
    public interface Credentials {

        /**
         * Lends the token answering the need.
         *
         * @param need The complete review need and project credential choice.
         * @return The credential, to be used for one call and dropped.
         * @throws PlaceUnreadable When the vault is shut or does not hold it.
         */
        ForgeCredential lend(ReviewNeed need) throws PlaceUnreadable;

        /**
         * Returns this machine's vault.
         *
         * @param context The machine.
         * @return It.
         */
        static Credentials of(final PoreloContext context) {
            return need -> MachineTaskRights.lend(context, need);
        }
    }

    /** The repository's path at the exact web origin of its reviews instance. */
    private static URI repositoryAddress(final ForgeInstance forge, final String upstream) {
        return NeedCredentials.reviewAddress(upstream, forge.service());
    }

    /** No pull request is open from the branch. */
    public static final class NoneOpen extends Exception {

        @Serial private static final long serialVersionUID = 1L;

        private final String branch;

        /**
         * Constructor.
         *
         * @param branch The branch.
         */
        public NoneOpen(final String branch) {
            super("no pull request is open from " + branch, null, false, false);
            this.branch = branch;
        }

        /**
         * Returns the branch.
         *
         * @return Its name.
         */
        public String branch() {
            return branch;
        }
    }

    /**
     * Returns the pull request open from a branch at a forge.
     *
     * @param forge The forge the upstream is at.
     * @param upstream The repository, as the project file names it.
     * @param branch The branch.
     * @return The pull request.
     * @throws PlaceUnreadable When no adapter reads the forge, the vault lends no token, or the
     *     adapter answers no pull request of this forge.
     * @throws NoneOpen When none is open from the branch.
     */
    public PullRequestRef of(final ForgeInstance forge, final String upstream, final String branch)
            throws PlaceUnreadable, NoneOpen {
        final Optional<String> url =
                adapter.pullRequestOf(
                        forge.adapter(),
                        forge.service().address(),
                        lent(credentials, forge, upstream),
                        target(forge, upstream),
                        branch);
        if (url.isEmpty()) {
            throw new NoneOpen(branch);
        }
        return checked(forge, upstream, url.get());
    }

    /** Lends the token that reads a repository's reviews. */
    static ForgeCredential lent(
            final Credentials credentials, final ForgeInstance forge, final String upstream)
            throws PlaceUnreadable {
        return credentials.lend(forge.need(repositoryAddress(forge, upstream), "read", null));
    }

    /** The repository's address as the adapter is asked for it: at the reviews instance. */
    static String target(final ForgeInstance forge, final String upstream) {
        final URI git =
                URI.create(
                        upstream.contains("://")
                                ? upstream
                                : "ssh://" + upstream.replaceFirst(":", "/"));
        final String path = git.getRawPath();
        return forge.service().address() + (path == null ? "" : path.replaceFirst("^/", ""));
    }

    /**
     * Returns a pull request an adapter answered, once its address is one of the repository's.
     *
     * @param forge The forge asked.
     * @param upstream The repository asked about.
     * @param url What the adapter answered.
     * @return The pull request.
     * @throws PlaceUnreadable When it is no pull request's address, or another repository's.
     */
    static PullRequestRef checked(
            final ForgeInstance forge, final String upstream, final String url)
            throws PlaceUnreadable {
        final String name = forge.adapter();
        final PullRequestRef ref;
        try {
            ref = PullRequestRef.of(new URI(url));
        } catch (URISyntaxException | IllegalArgumentException ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "the forge adapter " + name + " answered no pull request's address");
        }
        if (!NeedCredentials.origin(ref.url()).equalsIgnoreCase(forge.service().address())) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "the forge adapter " + name + " answered a pull request at another forge");
        }
        if (!RunPlaceCheck.within(repositoryAddress(forge, upstream).toString(), ref)) {
            // Another repository at the same instance is another's: its pull request is no
            // answer, whatever the adapter says, and no need for it is stated.
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "the forge adapter "
                            + name
                            + " answered a pull request at another repository than the project's");
        }
        return ref;
    }
}
