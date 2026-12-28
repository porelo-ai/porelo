package org.fuin.porelo.app.organization;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.AdapterText;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewAddress;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.Proposals;
import org.fuin.porelo.organization.access.Proposals.Pull;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Card proposals as pull requests, asked of the organization forge's adapter with the token lent
 * for the organization's forge. Nothing of a forge's own format or address is known here: the
 * adapter is started for each call, handed the token for that call, and stopped.
 *
 * <p>Whatever the adapter answers is checked before it is used or shown: a pull request's address
 * must lie below the organization's repository, its number must be positive and listed once, and a
 * fork must lie in the acting login's account. A listed pull request that cannot be a person's card
 * proposal by what its row says - an opening field absent, an author that is no login, a branch
 * other than that login's card branch - is passed over without being read, so one a stranger opened
 * or left behind stops no one's; one that can be is read afresh, and a field its read leaves out
 * refuses. When the adapter refuses or fails, the message ends with what it said, as {@link #words}
 * makes it safe to show; nothing else it answers is repeated.
 */
final class ForgeCardProposals implements Proposals.Forge {

    /** The most pages of pull requests one state is read in, so a list that never ends is cut. */
    static final int MOST_PAGES = 100;

    /** The port https means when an address names none. */
    private static final int HTTPS = 443;

    private final ForgeAddress address;

    private final String adapter;

    private final ForgeAccess access;

    private final Supplier<InstalledReviewReader> adapters;

    /** The organization's repository, as its web address. */
    private final String repository;

    /** What the adapter declares of its forge, once it was asked. */
    private @Nullable ForgeFacts facts;

    /** The login the token stands for, as {@link #login()} last answered it. */
    private @Nullable String account;

    /** That account's id at the forge, which a renamed account keeps. */
    private @Nullable String accountId;

    /**
     * Constructor.
     *
     * @param address The organization's repository.
     * @param adapter The name of the forge's adapter, for messages.
     * @param access The forge's instance and the token lent for each call.
     * @param adapters Starts the adapter for one call; the caller closes it.
     */
    ForgeCardProposals(
            final ForgeAddress address,
            final String adapter,
            final ForgeAccess access,
            final Supplier<InstalledReviewReader> adapters) {
        this.address = Objects.requireNonNull(address, "address");
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        this.access = Objects.requireNonNull(access, "access");
        this.adapters = Objects.requireNonNull(adapters, "adapters");
        this.repository =
                address.forge() + "/" + address.organization() + "/" + address.repository();
    }

    @Override
    public String login() {
        final ReviewAccount answered = asking("account", reader -> reader.account(access));
        if (!PersonCard.isLogin(answered.login())) {
            throw failed("the forge returned no usable login; check the lent token");
        }
        account = answered.login();
        accountId = answered.id();
        return answered.login();
    }

    @Override
    public List<Pull> list() {
        final List<Pull> pulls = new ArrayList<>();
        for (final PullRequestRow row : rows(ReviewFacts.State.OPEN)) {
            if (proposes(row.opening())) {
                pulls.add(pull(row.url(), row.number()));
            }
        }
        return List.copyOf(pulls);
    }

    @Override
    public Pull read(final Pull pull) {
        return pull(checked(pull.url()), pull.number());
    }

    @Override
    public String pullRequestRef(final long number) {
        ForgeFacts declared = facts;
        if (declared == null) {
            declared = asking("read", reader -> reader.description().facts());
            facts = declared;
        }
        return declared.pullRequestRef(number)
                .orElseThrow(
                        () ->
                                failed(
                                        "the forge adapter "
                                                + adapter
                                                + " does not name the ref of a pull request's"
                                                + " head; install one that does"));
    }

    /**
     * Names the fork's git address: the organization's own, its owner segment, the one right before
     * the repository, given to the login. A host that bears the organization's name stays.
     *
     * @param url The organization repository's git address.
     * @param organization Its owner.
     * @param login The fork's owner.
     * @return The fork's git address.
     */
    static String forkUrl(final String url, final String organization, final String login) {
        for (final String before : new String[] {"/", ":"}) {
            final String owner = before + organization + "/";
            final int at = url.lastIndexOf(owner);
            if (at >= 0 && url.indexOf('/', at + owner.length()) < 0) {
                return url.substring(0, at)
                        + before
                        + login
                        + "/"
                        + url.substring(at + owner.length());
            }
        }
        throw failed("cannot name the fork of " + organization + "'s repository");
    }

    @Override
    public String fork(final String login) {
        acting(login);
        final ForkedRepository fork = asking("fork", reader -> reader.fork(access, address.url()));
        if (!inAccount(fork.repository(), login)) {
            throw failed(
                    "the forge named a fork outside " + login + "'s account; nothing is pushed");
        }
        return forkUrl(address.url(), address.organization(), login);
    }

    @Override
    public Pull open(final String login, final boolean fork) {
        acting(login);
        final String branch = "porelo-card-" + login;
        final @Nullable String from = fork ? login : null;
        // One opened by an earlier ask whose answer was lost is found, never opened twice.
        final @Nullable FoundPullRequest already =
                asking("read", reader -> reader.pullRequestOf(access, address.url(), branch, from));
        final String url;
        final long number;
        if (already != null) {
            url = already.url();
            number = numbered(already.number());
        } else {
            final String title = "Proposed card for " + login;
            final String body =
                    "This person's signed first card grants nothing until an organization admin accepts its unchanged commit.";
            final PullRequest opened =
                    asking(
                            "open",
                            reader ->
                                    reader.open(access, address.url(), branch, title, from, body));
            url = opened.url();
            number = numbered(opened.number());
        }
        return pull(checked(url), number);
    }

    /**
     * Closes a pull request after the comment, at the address it was listed or read at. A close
     * whose answer was lost is read before it is asked again, once, and without the comment, which
     * went with the first ask.
     */
    @Override
    public void close(final Pull pull, final String comment) {
        final String url = checked(pull.url());
        @Nullable String saying = comment;
        for (int attempt = 0; ; attempt++) {
            final @Nullable String said = saying;
            try {
                asking(
                        "close",
                        reader -> {
                            reader.close(access, url, said);
                            return url;
                        });
                return;
            } catch (UnknownOutcome lost) {
                final ReviewFacts facts = asking("read", reader -> reader.pullRequest(access, url));
                if (facts.state() != ReviewFacts.State.OPEN) {
                    return;
                }
                if (attempt > 0) {
                    throw failed(
                            "the forge did not say whether it closed the pull request; read it on the forge");
                }
                saying = null;
            }
        }
    }

    /** Refuses a fork or a pull request for any login but the one the token stands for. */
    private void acting(final String login) {
        if (!PersonCard.isLogin(login) || !login.equals(account)) {
            throw new Refused(Refused.USAGE, "expected the forge login the token stands for", null);
        }
    }

    /**
     * Whether a listed pull request can be a person's card proposal by what its row says: opened by
     * a login from that login's card branch, of its own fork or the organization's repository, into
     * main. One opened under the token's login by another account, as after a rename, is not the
     * token's person's.
     */
    private boolean proposes(final PullRequestOpening opening) {
        final @Nullable String author = opening.author();
        final @Nullable String source = opening.sourceOwner();
        if (author == null
                || source == null
                || opening.branch() == null
                || opening.baseBranch() == null
                || !PersonCard.isLogin(author)
                || !("porelo-card-" + author).equals(opening.branch())
                || !"main".equals(opening.baseBranch())
                || !(source.equals(author) || source.equals(address.organization()))) {
            return false;
        }
        final @Nullable String id = opening.authorId();
        return !(author.equals(account)
                && id != null
                && accountId != null
                && !id.equals(accountId));
    }

    /** Every row in one state, all pages, each one's address, number and state checked. */
    private List<PullRequestRow> rows(final ReviewFacts.State state) {
        final List<PullRequestRow> rows = new ArrayList<>();
        final Set<Long> numbers = new HashSet<>();
        @Nullable String cursor = null;
        for (int page = 0; page < MOST_PAGES; page++) {
            final @Nullable String from = cursor;
            final PullRequestPage read =
                    asking(
                            "list",
                            reader ->
                                    reader.pullRequests(access, address.url(), state, null, from));
            for (final PullRequestRow row : read.pullRequests()) {
                checked(row.url());
                if (row.number() < 1 || !numbers.add(row.number())) {
                    throw failed(
                            "the forge listed no usable pull request numbers; read the list on the"
                                    + " forge");
                }
                if (row.state() != state) {
                    throw failed(
                            "the forge listed a pull request in another state than asked; read the"
                                    + " list on the forge");
                }
                rows.add(row);
            }
            cursor = read.cursor();
            if (cursor == null) {
                return rows;
            }
        }
        throw failed("too many pull requests; narrow the open list on the forge and read again");
    }

    /**
     * A pull request read afresh: the facts the forge gives now, each one this needs required, its
     * head's repository the source owner's of the organization repository's name at the forge. A
     * forge that does not say one does not make it empty, and one whose answers disagree is not
     * believed; the read fails.
     */
    private Pull pull(final String url, final long number) {
        final ReviewFacts facts = asking("read", reader -> reader.pullRequest(access, url));
        if (facts.number() != null && facts.number() != number) {
            throw failed(
                    "the forge answered another pull request than asked; read it on the forge");
        }
        final PullRequestOpening opening = facts.opening();
        final String source = said(opening.sourceOwner(), "source owner");
        if (!isHeadRepository(facts.repository(), source)) {
            throw failed(
                    "the forge answered a head repository its source owner does not hold; read the"
                            + " pull request on the forge");
        }
        return new Pull(
                number,
                url,
                said(opening.author(), "author"),
                said(opening.branch(), "branch"),
                said(opening.baseBranch(), "base branch"),
                said(facts.head(), "commit"),
                said(opening.openedAt(), "opening time").toString(),
                facts.state() == ReviewFacts.State.OPEN,
                facts.state() == ReviewFacts.State.MERGED,
                source);
    }

    private static <T> T said(final @Nullable T value, final String field) {
        if (value == null || value instanceof String text && text.isBlank()) {
            throw failed(
                    "the forge does not say the pull request's "
                            + field
                            + "; read it on the forge");
        }
        return value;
    }

    /**
     * Refuses an address the adapter answered that does not lie below the organization's repository
     * at its forge, or that holds the token.
     */
    private String checked(final String url) {
        if (!ReviewAddress.isPullRequestOf(url, repository, access.token())) {
            throw failed("the forge returned no usable pull request URL; read it on the forge");
        }
        return url;
    }

    /** Refuses an adapter that does not say the number of a pull request it opened or found. */
    private long numbered(final @Nullable Long number) {
        if (number == null) {
            throw failed(
                    "the forge adapter "
                            + adapter
                            + " does not say the pull request's number; install one that does");
        }
        return number;
    }

    /**
     * Whether an address is the head's repository a pull request names: the source owner's, of the
     * organization repository's name, at its forge. Forges compare the names without case.
     */
    private boolean isHeadRepository(final String repository, final String owner) {
        final URI uri;
        try {
            uri = new URI(repository);
        } catch (java.net.URISyntaxException ex) {
            return false;
        }
        final String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        final String expected = "/" + owner + "/" + address.repository();
        return atForge(uri)
                && (path.equalsIgnoreCase(expected) || path.equalsIgnoreCase(expected + ".git"))
                && uri.getRawQuery() == null
                && uri.getRawFragment() == null;
    }

    /** Whether a fork's address is the repository's name in the login's account at the forge. */
    private boolean inAccount(final String repository, final String login) {
        final URI uri;
        try {
            uri = new URI(repository);
        } catch (java.net.URISyntaxException ex) {
            return false;
        }
        final String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
        final String expected = "/" + login + "/" + address.repository();
        // Forges compare account and repository names without regard to case.
        return atForge(uri)
                && (path.equalsIgnoreCase(expected) || path.equalsIgnoreCase(expected + ".git"))
                && uri.getRawQuery() == null
                && uri.getRawFragment() == null
                && !repository.contains(access.token());
    }

    private boolean atForge(final URI uri) {
        final URI forge = address.forge();
        return "https".equals(uri.getScheme())
                && uri.getRawUserInfo() == null
                && uri.getHost() != null
                && uri.getHost().equalsIgnoreCase(forge.getHost())
                && port(uri) == port(forge);
    }

    /** An https address's port, 443 where it names none. */
    static int port(final URI uri) {
        return uri.getPort() == -1 ? HTTPS : uri.getPort();
    }

    /** Asks the adapter, started for this call alone, and stops it. */
    private <T> T asking(final String function, final Function<InstalledReviewReader, T> ask) {
        try (InstalledReviewReader reader = adapters.get()) {
            return ask.apply(reader);
        } catch (org.fuin.porelo.build.api.LendingRefused ex) {
            final Refused refused = failed(String.valueOf(ex.getMessage()));
            refused.initCause(ex);
            throw refused;
        } catch (ForgeReviewRefused ex) {
            if (ex.reason() == ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN
                    && "close".equals(function)) {
                throw new UnknownOutcome();
            }
            throw refused(ex);
        } catch (FunctionNotSupported ex) {
            throw failed(
                    "the forge adapter "
                            + adapter
                            + " does not serve "
                            + function
                            + "; install one that does");
        } catch (BuildReaderException ex) {
            throw failed(
                    "the forge adapter "
                            + adapter
                            + " failed or could not be started; ask again; it said: "
                            + words(ex));
        } catch (Refused | UnknownOutcome ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw failed("the forge returned an unusable pull request; read it on the forge");
        }
    }

    private Refused refused(final ForgeReviewRefused refusal) {
        final String next =
                switch (refusal.reason()) {
                    case CREDENTIAL_REFUSED ->
                            "the forge refused the lent token; check the token and ask again";
                    case RATE_LIMITED -> "the forge limits how often it is asked; ask again later";
                    case WRITE_OUTCOME_UNKNOWN ->
                            "the forge did not say whether the change was made; read the forge and ask again";
                    default ->
                            "the forge refused the pull request operation or could not answer; check the token and read the forge";
                };
        return failed(next + "; the forge adapter " + adapter + " said: " + words(refusal));
    }

    /**
     * What the adapter said, as a person may read it: without the lent token, bounded, and with no
     * character that steers a terminal or hides text. The exception itself is not kept as a cause,
     * since it holds the words as they came.
     */
    private String words(final RuntimeException said) {
        return RegistryText.printable(AdapterText.shown(said.getMessage(), access.token()));
    }

    private static Refused failed(final String why) {
        return new Refused(Refused.CANNOT_SAY, why, null);
    }

    /** A close sent whose answer never came: read before it is sent again. */
    private static final class UnknownOutcome extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnknownOutcome() {
            super("the close's answer was lost", null, false, false);
        }
    }
}
