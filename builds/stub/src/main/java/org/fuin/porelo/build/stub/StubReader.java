package org.fuin.porelo.build.stub;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.fuin.porelo.build.api.AdminWriter;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.RepositoryCreated;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewProtocol;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * A build reader for the tests: it answers from a file instead of a forge, read again on every
 * call, so a test moves a build from running to failed by writing the file.
 *
 * <p>The file is {@code answers.json} beside the executable, or what {@code
 * PORELO_BUILD_STUB_ANSWERS} names:
 *
 * <pre>
 * {"token": "the one the vault holds",
 *  "heads": {"porelo/fix-login": "4f2a…"},
 *  "builds": {"4f2a…": {"verdict": "failure", "jobs": [{"name": "Build / test", "result": "failure", "log": "…"}],
 *                       "detail": ""}},
 *  "refuse": {"reason": "RATE_LIMITED", "detail": "…", "retryAfter": 30}}
 * </pre>
 *
 * {@code heads} maps a branch at the forge to its head commit: the branch the task's work reaches
 * there, which for an online task is {@code porelo/<task>}, not the task's name. A repository's
 * address there maps its own branches in place of those. A {@code token} there is the only one
 * accepted; any other is refused as the forge would refuse it, so a test sees that the token Porelo
 * sends is the vault's. A {@code refuse} refuses every call. Its jobs are listed once the verdict
 * is failure or final, each with its log when it failed, or every one's when every log is asked for
 * and the verdict is final, or no log for {@link Build.Logs#NONE} - as a forge's reader does.
 *
 * <p>{@code gitAddresses} lists where it describes its forge as hosting git; without it, it
 * describes none. What only it knows of its forge - its pages of keys, the ref of a pull request's
 * head, the user name for a token and the name to show - are values no real forge has, each absent
 * when {@code leaveOut} lists its member.
 *
 * <p>It answers the review contract from the same file:
 *
 * <pre>
 * {"reviews": {"https://forge.example/o/n/pull/1": {
 *     "facts": {"repository": "https://forge.example/o/n", "head": "4f2a…", "base": "…", "mergeBase": "…",
 *               "state": "open", "approved": false},
 *     "pages": [{… a profile 2 page …}, …],
 *     "postedAs": {"porelo/forgeAccountId": "77", "porelo/forgeAccountName": "reviewer"}},
 *   "https://forge.example/o/n/pull/2": {
 *     "facts": {"repository": "https://forge.example/o/n", "head": "4f2a…", "base": "…", "mergeBase": "…",
 *               "state": "merged", "approved": true, "mergeCommit": "…", "mergedHead": "main",
 *               "decidedAt": "2026-11-20T10:15:30Z"},
 *     "pages": [{… a profile 2 page …}, …]}},
 *  "accounts": {"sha256:9b1c…": {"porelo/forgeAccountId": "78", "porelo/forgeAccountName": "author"},
 *              "sha256:4d7e…": {"noAccount": true}},
 *  "signIn": {"https://forge.example/": {"kind": "device", "authorizationUrl": "https://auth.example/device",
 *                                         "tokenUrl": "https://auth.example/token", "clientId": "stub-client",
 *                                         "scopes": "repo"}},
 *  "openPullRequests": {"porelo/fix-login": "https://forge.example/o/n/pull/1"},
 *  "opens": {"porelo/new-work": "https://forge.example/o/n/pull/3"},
 *  "leaveOut": ["thread-resolve"],
 *  "reviewRefuse": {"reason": "RATE_LIMITED", "retryAfter": 30}}
 * </pre>
 *
 * {@code facts} are a pull request's as the contract answers them, {@code approved} and, for a
 * merged or closed one, {@code decidedAt} among them, and {@code pages} its conversation, one
 * profile 2 page each, the cursor of the next being its index; a page past 100 results or 1 MiB
 * spills onto pages of its own. Each {@code Post} is written as one line to {@link #POSTS} beside
 * the answers - its address, its thread, the guid it is given then, the account it went out under,
 * and its document, never the token - and its result joins the last page of that conversation with
 * that guid, its thread, and as {@code forge-account} under that account: the one {@code accounts}
 * names for the token by {@link #tokenKey}, else what {@code postedAs} names, else the stub's own
 * ({@link #ACCOUNT_ID}, {@link #ACCOUNT_NAME}). The facts' {@code account}, unless they name one,
 * is that same account, as {@code id} and {@code login}. Every {@code forge-account} result carries
 * {@code porelo/createdAt}: the one its page in the answers gives, else {@link #FIRST_CREATED_AT}
 * one second later per result before it in the conversation. A reply names a thread the
 * conversation holds or is refused, and in a thread the answers mark {@code porelo/outdated} its
 * result carries that mark and the thread's {@code porelo/originalRevisionId} too; a new comment
 * opens a thread of its own. Each {@code Resolve} of a thread the conversation holds is written as
 * one line to the same file - its address, the thread under {@code resolve} and the account - and
 * every page afterwards shows that thread resolved. {@code OpenPullRequest} answers the one {@code
 * openPullRequests} names for the branch as found, else the one {@code opens} names as opened, else
 * refuses as {@code NoSuchPullRequest}; its number is left out when {@code leaveOut} lists {@code
 * number}. A key of {@code openPullRequests} and {@code opens} is the branch for one of upstream's
 * own branches, and {@code <owner>:<branch>} for a branch of that owner's fork: a call names both,
 * and one never matches the other. {@code PullRequests} answers the rows {@code pullRequests} lists
 * for the upstream, in the state asked - in every state where {@code everyState} is true, as a
 * broken adapter would - and, when one is named, by that author, on one page, or {@code pageSize}
 * rows to a page with the next page's offset as the cursor ({@code loopCursor} answers the same
 * cursor on every page, as a broken adapter would); each row is {@code url}, {@code number}, {@code
 * title}, {@code head}, {@code state} and the opening fields the answers give. {@code Fork} answers
 * {@code https://<upstream's host>/<account>/<name>}, the account the one the token stands for, or
 * the address {@code forks} names for the upstream, forked the first time for that upstream and
 * account. {@code Close} of an open pull request posts its comment, then closes it: its facts
 * answer closed from then on. One already closed or merged is done with no comment; a comment the
 * account already posted there with the same text is not posted again, but on a pull request {@code
 * repeatComments} names, as an adapter would that does not look; a pull request {@code loseClose}
 * names loses the answer of a close that posted its comment, after the comment, and one {@code
 * loseCloses} names loses every close's answer before it closes, each answered {@code
 * WriteOutcomeUnknown}. {@code CreateRepository} answers {@code https://<api's
 * host>/<organization>/<name>}, created unless {@code repositories} lists {@code
 * <organization>/<name>}; {@code adminRefuse} refuses it, a reason of {@link
 * ForgeAdminRefused.Reason}. Each open, close, fork and repository made is written as one line to
 * {@link #CALLS} beside the answers - the call, what it named and the account, never the token.
 * {@code SignIn} answers the grant {@code signIn} names for the instance's address, with its {@code
 * clientId} where it names one and else the one the person set, and refuses as unreachable for an
 * instance it does not name. An {@code accounts} entry {@code {"noAccount": true}} makes {@code
 * Account} answer {@code NoAccount} for that token; a token it does not name is unreachable. The
 * stub also answers the directory and the administration contracts, from {@code directory}, {@code
 * deployKeys} and their refusals, as {@link StubForge} describes. The stub describes the services
 * with every function it serves - review {@code read}, {@code open}, {@code comment}, {@code
 * thread-open}, {@code thread-resolve}, {@code account} and {@code sign-in}, build {@code
 * read-status} and {@code read-log}, each taking a {@code token} - but those {@code leaveOut}
 * names, as the answers say at its start; a name leaves the function out of every service that has
 * one by it. A call to one left out is answered {@code NotSupported} without reaching it. A {@code
 * reviewRefuse} refuses every review call, a reason of {@link ForgeReviewRefused.Reason} with its
 * {@code retryAfter} or {@code field}; the {@code token} holds for the review calls too.
 */
public final class StubReader implements BuildReader, ReviewReader, DirectoryReader, AdminWriter {

    /**
     * The forge a project file names to read builds from this reader, chosen apart from the stub
     * agent's name.
     */
    public static final String FORGE = "stub-forge";

    /**
     * The environment variable that names the answers, for a test that cannot write beside the
     * executable.
     */
    public static final String ANSWERS = "PORELO_BUILD_STUB_ANSWERS";

    /** The file beside the answers each {@code Post} is written to, one JSON line each. */
    public static final String POSTS = "review-posts.jsonl";

    /**
     * The file beside the answers each open, close, fork and repository made is written to, one
     * JSON line each, never with the token.
     */
    public static final String CALLS = "forge-calls.jsonl";

    /** When the stub's forge says a pull request it closed was closed. */
    public static final Instant CLOSED_AT = Instant.parse("2026-01-02T00:00:00Z");

    /**
     * The answers' map from a token, by {@link #tokenKey}, to the forge account it stands for, as
     * {@code porelo/forgeAccountId} and {@code porelo/forgeAccountName}.
     */
    public static final String ACCOUNTS = "accounts";

    /**
     * Returns what the answers name a token by: its SHA-256, never the token.
     *
     * @param token The token.
     * @return {@code sha256:} and the digest in lowercase hex.
     */
    public static String tokenKey(final String token) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java platform has SHA-256", ex);
        }
    }

    /** The forge account id a posted result carries when the answers name none. */
    public static final String ACCOUNT_ID = "4242";

    /** The forge account name a posted result carries when the answers name none. */
    public static final String ACCOUNT_NAME = "porelo-stub";

    /**
     * The time a {@code forge-account} result carries when the answers give it none: this for the
     * conversation's first result, one second later for each result after it.
     */
    public static final Instant FIRST_CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    /** The first thread id a new comment opens, so a test tells it from the ones it wrote. */
    private static final long FIRST_THREAD = 9_000_000_000L;

    private final Path answers;

    /** What the stub describes, read from its answers at the first ask and kept. */
    private @Nullable AdapterDescription described;

    /**
     * Constructor.
     *
     * @param answers The file to answer from.
     */
    public StubReader(final Path answers) {
        this.answers = answers;
    }

    /**
     * Runs the stub as a reader executable.
     *
     * @param arguments {@code describe}, or {@code serve <socket>}.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                new StubReader(
                        answers(
                                System.getenv(ANSWERS),
                                ProcessHandle.current().info().command().orElse(FORGE))),
                arguments);
    }

    /**
     * Returns where the answers are.
     *
     * @param named What {@link #ANSWERS} says, or {@code null}.
     * @param command The running executable.
     * @return The file.
     */
    static Path answers(final @Nullable String named, final String command) {
        if (named != null && !named.isBlank()) {
            return Path.of(named);
        }
        final Path parent = Path.of(command).toAbsolutePath().getParent();
        return (parent == null ? Path.of(".") : parent).resolve("answers.json");
    }

    /** The review functions the stub serves unless its answers leave some out. */
    static final List<String> REVIEW_FUNCTIONS =
            List.of(
                    "account",
                    "sign-in",
                    "read",
                    "open",
                    "comment",
                    "thread-open",
                    "thread-resolve",
                    "list",
                    "close",
                    "fork");

    /** The administration functions the stub serves unless its answers leave some out. */
    static final List<String> ADMIN_FUNCTIONS =
            java.util.stream.Stream.concat(
                            java.util.stream.Stream.of("repository-create"),
                            StubForge.ADMIN_FUNCTIONS.stream())
                    .toList();

    /** Where this forge lists an account's keys; no real forge does there. */
    static final String ACCOUNT_KEYS_PAGE = "people/<login>/ssh-keys";

    /** Where this forge keeps a repository's deploy keys; no real forge does there. */
    static final String DEPLOY_KEYS_PAGE = "<owner>/<repository>/access/deploy-keys";

    /** The ref this forge keeps a pull request's head at; no real forge does there. */
    static final String PULL_REQUEST_REF = "refs/proposed/<number>/tip";

    /** The user name this forge takes a token under, as the acceptance kit's git forge does. */
    static final String GIT_USER_NAME = "stub-forge-token";

    /** The name this forge's product is shown by. */
    static final String DISPLAY_NAME = "Stub Forge";

    /** The build functions the stub serves unless its answers leave some out. */
    static final List<String> BUILD_FUNCTIONS = List.of("read-status", "read-log");

    /**
     * Describes both services with the functions the stub serves, less those its answers leave out;
     * answers not there yet leave none out. Read once, at the first ask, and kept.
     */
    @Override
    public synchronized AdapterDescription describe() {
        if (described == null) {
            described = describing();
        }
        return described;
    }

    private AdapterDescription describing() {
        final List<String> leftOut = new ArrayList<>();
        final List<String> hosting = new ArrayList<>();
        final List<org.fuin.porelo.wire.adapter.ForgeFacts.KnownHost> known = new ArrayList<>();
        try {
            if (Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> read) {
                if (read.get("leaveOut") instanceof List<?> listed) {
                    listed.forEach(each -> leftOut.add(text(each)));
                }
                // Where the forge hosts git, so a test makes an instance this adapter's own.
                if (read.get("gitAddresses") instanceof List<?> addresses) {
                    addresses.forEach(each -> hosting.add(text(each)));
                }
                // A host the answers name as this forge's, so a test makes a host a forge's
                // without an adapter of a real forge installed.
                if (read.get("knownHosts") instanceof List<?> hosts) {
                    for (final Object each : hosts) {
                        if (each instanceof Map<?, ?> host) {
                            known.add(
                                    new org.fuin.porelo.wire.adapter.ForgeFacts.KnownHost(
                                            text(host.get("host")), text(host.get("label"))));
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            // No answers yet, or none readable: the stub describes everything it serves.
        }
        final AdapterDescription.Service review =
                AdapterDescription.Service.of(
                        ForgeContracts.REVIEW, List.of("token"), kept(REVIEW_FUNCTIONS, leftOut));
        final AdapterDescription.Service build =
                AdapterDescription.Service.of(
                        ForgeContracts.BUILD, List.of("token"), kept(BUILD_FUNCTIONS, leftOut));
        final AdapterDescription.Service directory =
                AdapterDescription.Service.of(
                        ForgeContracts.DIRECTORY,
                        List.of("token"),
                        kept(StubForge.DIRECTORY_FUNCTIONS, leftOut));
        final List<AdapterDescription.Service> services =
                new ArrayList<>(List.of(review, build, directory));
        final String[] admin = kept(ADMIN_FUNCTIONS, leftOut);
        if (admin.length > 0) {
            services.add(
                    AdapterDescription.Service.of(ForgeContracts.ADMIN, List.of("token"), admin));
        }
        return new AdapterDescription(
                FORGE,
                services,
                hosting,
                new org.fuin.porelo.wire.adapter.ForgeFacts(
                        List.of(),
                        List.of(),
                        null,
                        null,
                        known,
                        fact("accountKeysPage", ACCOUNT_KEYS_PAGE, leftOut),
                        fact("deployKeysPage", DEPLOY_KEYS_PAGE, leftOut),
                        fact("pullRequestRef", PULL_REQUEST_REF, leftOut),
                        fact("gitUserName", GIT_USER_NAME, leftOut),
                        fact("displayName", DISPLAY_NAME, leftOut)));
    }

    /** A fact of its forge, or none where the answers leave its member of the describe out. */
    private static @Nullable String fact(
            final String member, final String value, final List<String> leftOut) {
        return leftOut.contains(member) ? null : value;
    }

    private static String[] kept(final List<String> functions, final List<String> leftOut) {
        return functions.stream().filter(f -> !leftOut.contains(f)).toArray(String[]::new);
    }

    /**
     * Answers the sign-in the answers' {@code signIn} names for the instance, given as {@code api}
     * (the instance's address): its {@code kind}, {@code authorizationUrl}, {@code tokenUrl},
     * {@code scopes} and, where the answers give one, its {@code clientId}, else the one the person
     * set. An instance the answers do not name is unreachable.
     */
    @Override
    public org.fuin.porelo.build.api.SignInGrant signIn(
            final String api, final @Nullable String clientId) {
        final Object parsed;
        try {
            parsed = Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        if (!(parsed instanceof Map<?, ?> all)
                || !(all.get("signIn") instanceof Map<?, ?> grants)
                || !(grants.get(api) instanceof Map<?, ?> grant)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        return new org.fuin.porelo.build.api.SignInGrant(
                "browser".equals(text(grant.get("kind")))
                        ? org.fuin.porelo.build.api.SignInGrant.Kind.BROWSER
                        : org.fuin.porelo.build.api.SignInGrant.Kind.DEVICE,
                text(grant.get("authorizationUrl")),
                text(grant.get("tokenUrl")),
                grant.get("clientId") == null ? clientId : text(grant.get("clientId")),
                text(grant.get("scopes")));
    }

    @Override
    public org.fuin.porelo.build.api.ReviewAccount account(final ForgeAccess access) {
        final Object named = accounts(access).get(tokenKey(access.token()));
        if (!(named instanceof Map<?, ?> account)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        if (Boolean.TRUE.equals(account.get("noAccount"))) {
            // The forge took the token and shows no account for it, as for an app's installation.
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_ACCOUNT);
        }
        return new org.fuin.porelo.build.api.ReviewAccount(
                text(account.get("porelo/forgeAccountId")),
                text(account.get("porelo/forgeAccountName")));
    }

    @Override
    public PersonProfile profile(final OptionalAccess access, final String login) {
        return new StubForge(answers).profile(access, login);
    }

    @Override
    public List<String> keys(
            final OptionalAccess access, final String login, final DirectoryReader.KeyKind kind) {
        return new StubForge(answers).keys(access, login, kind);
    }

    @Override
    public List<String> hostKeys(final String api) {
        return new StubForge(answers).hostKeys(api);
    }

    @Override
    public DirectoryReader.Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        return new StubForge(answers).membership(access, organization, login);
    }

    @Override
    public List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        return new StubForge(answers).reach(access, organization, repository);
    }

    @Override
    public RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        return new StubForge(answers).repositories(access, organization, cursor);
    }

    @Override
    public boolean installation(final ForgeAccess access) {
        return new StubForge(answers).installation(access);
    }

    @Override
    public @Nullable String revision(final ForgeAccess access, final String repository) {
        return new StubForge(answers).revision(access, repository);
    }

    @Override
    public ReachablePage reachable(
            final ForgeAccess access,
            final @Nullable String search,
            final @Nullable String cursor) {
        return new StubForge(answers).reachable(access, search, cursor);
    }

    @Override
    public List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
        return new StubForge(answers).deployKeys(access, repository);
    }

    @Override
    public DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        return new StubForge(answers).addDeployKey(access, repository, title, key, readOnly);
    }

    @Override
    public void removeDeployKey(
            final ForgeAccess access, final String repository, final String id) {
        new StubForge(answers).removeDeployKey(access, repository, id);
    }

    @Override
    public synchronized PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        final Map<?, ?> read = reviews(access);
        final String key = from == null ? branch : from + ":" + branch;
        final PullRequest answer;
        if (read.get("openPullRequests") instanceof Map<?, ?> open && open.get(key) != null) {
            answer = pullRequest(read, open.get(key), false);
        } else if (read.get("opens") instanceof Map<?, ?> opens && opens.get(key) != null) {
            answer = pullRequest(read, opens.get(key), true);
        } else {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        }
        final Map<String, Object> line = call("OpenPullRequest", access);
        line.put("upstream", upstream);
        line.put("branch", branch);
        if (from != null) {
            line.put("from", from);
        }
        if (title != null) {
            line.put("title", title);
        }
        if (body != null) {
            line.put("body", body);
        }
        line.put("url", answer.url());
        line.put("opened", Boolean.valueOf(answer.opened()));
        record(line, ForgeReviewRefused.Reason.UNREACHABLE);
        return answer;
    }

    @Override
    public PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        final Map<?, ?> answers = reviews(access);
        final int size = answers.get("pageSize") instanceof Number number ? number.intValue() : 0;
        if (cursor != null && size <= 0) {
            throw new IllegalArgumentException("the stub answers one page and no cursor");
        }
        final List<PullRequestRow> rows = new ArrayList<>();
        if (reviews(access).get("pullRequests") instanceof Map<?, ?> all
                && all.get(upstream) instanceof List<?> listed) {
            for (final Object each : listed) {
                if (!(each instanceof Map<?, ?> row)) {
                    continue;
                }
                final String url = text(row.get("url"));
                final ReviewFacts.State now = closed(url) ? ReviewFacts.State.CLOSED : stateOf(row);
                if ((now == state || Boolean.TRUE.equals(reviews(access).get("everyState")))
                        && (author == null || author.equals(row.get("author")))) {
                    rows.add(
                            new PullRequestRow(
                                    url,
                                    ((Number) java.util.Objects.requireNonNull(row.get("number")))
                                            .longValue(),
                                    text(row.get("title")),
                                    text(row.get("head")),
                                    now,
                                    opening(row)));
                }
            }
        }
        if (size <= 0) {
            return new PullRequestPage(rows, null);
        }
        final int from = cursor == null ? 0 : Integer.parseInt(cursor);
        final int to = Math.min(rows.size(), from + size);
        final boolean loops = Boolean.TRUE.equals(answers.get("loopCursor"));
        return new PullRequestPage(
                rows.subList(Math.min(from, to), to),
                loops ? "0" : to < rows.size() ? String.valueOf(to) : null);
    }

    private static ReviewFacts.State stateOf(final Map<?, ?> row) {
        return ReviewFacts.State.valueOf(text(row.get("state")).toUpperCase(java.util.Locale.ROOT));
    }

    /**
     * Closes an open pull request after its comment, or is done for one already closed or merged; a
     * comment the account already posted there with the same text is not posted again.
     */
    @Override
    public synchronized void close(
            final ForgeAccess access, final String url, final @Nullable String comment) {
        final ReviewFacts facts = pullRequest(access, url);
        if (facts.state() != ReviewFacts.State.OPEN) {
            return;
        }
        final String account = postingAccount(access, review(access, url));
        if (comment != null
                && (!commented(url, comment, account) || named(access, "repeatComments", url))) {
            final Map<String, Object> line = call("Comment", access);
            line.put("url", url);
            line.put("comment", comment);
            record(line, ForgeReviewRefused.Reason.UNREACHABLE);
            if (named(access, "loseClose", url)) {
                throw new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            }
        }
        if (named(access, "loseCloses", url)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
        final Map<String, Object> line = call("Close", access);
        line.put("url", url);
        record(line, ForgeReviewRefused.Reason.UNREACHABLE);
    }

    private boolean named(final ForgeAccess access, final String answer, final String url) {
        return reviews(access).get(answer) instanceof List<?> urls && urls.contains(url);
    }

    private boolean commented(final String url, final String comment, final String account) {
        return called().stream()
                .anyMatch(
                        each ->
                                "Comment".equals(each.get("call"))
                                        && url.equals(each.get("url"))
                                        && comment.equals(each.get("comment"))
                                        && account.equals(each.get("account")));
    }

    private boolean closed(final String url) {
        return called().stream()
                .anyMatch(each -> "Close".equals(each.get("call")) && url.equals(each.get("url")));
    }

    /**
     * Forks the upstream into the token's account: {@code https://<upstream's host>/<account>/<its
     * name>}, forked the first time for that upstream and account.
     */
    @Override
    public synchronized ForkedRepository fork(final ForgeAccess access, final String upstream) {
        final Map<?, ?> read = reviews(access);
        final String account = postingAccount(access, read);
        final String host = host(upstream);
        final String path = upstream.substring(upstream.lastIndexOf('/') + 1);
        final String name = path.endsWith(".git") ? path.substring(0, path.length() - 4) : path;
        if (host == null || name.isBlank()) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_REPOSITORY);
        }
        final String repository =
                read.get("forks") instanceof Map<?, ?> forks && forks.get(upstream) != null
                        ? text(forks.get(upstream))
                        : "https://" + host + "/" + account + "/" + name;
        final boolean forked =
                called().stream()
                        .noneMatch(
                                each ->
                                        "Fork".equals(each.get("call"))
                                                && upstream.equals(each.get("upstream"))
                                                && account.equals(each.get("account")));
        final Map<String, Object> line = call("Fork", access);
        line.put("upstream", upstream);
        line.put("repository", repository);
        line.put("forked", Boolean.valueOf(forked));
        record(line, ForgeReviewRefused.Reason.UNREACHABLE);
        return new ForkedRepository(repository, forked);
    }

    /**
     * Makes a repository at the api's host, or answers the one {@code repositories} lists; {@code
     * adminRefuse} refuses it.
     */
    @Override
    public synchronized RepositoryCreated createRepository(
            final ForgeAccess access,
            final String organization,
            final String name,
            final boolean isPrivate) {
        final Object parsed;
        try {
            parsed = Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        if (!(parsed instanceof Map<?, ?> read)) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        if (read.get("adminRefuse") instanceof Map<?, ?> refuse) {
            throw new ForgeAdminRefused(
                    ForgeAdminRefused.Reason.valueOf(text(refuse.get("reason"))));
        }
        if (read.get("token") != null && !text(read.get("token")).equals(access.token())) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.CREDENTIAL_REFUSED);
        }
        final String host = host(access.api());
        if (host == null) {
            throw new IllegalArgumentException("the stub cannot place the api");
        }
        final String full = organization + "/" + name;
        final boolean created =
                !(read.get("repositories") instanceof List<?> existing && existing.contains(full))
                        && called().stream()
                                .noneMatch(
                                        each ->
                                                "CreateRepository".equals(each.get("call"))
                                                        && full.equals(each.get("repository")));
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("call", "CreateRepository");
        line.put("repository", full);
        line.put("private", Boolean.valueOf(isPrivate));
        line.put("created", Boolean.valueOf(created));
        try {
            Files.writeString(
                    calls(answers),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        return new RepositoryCreated("https://" + host + "/" + full, created);
    }

    /**
     * Returns where each open, close, fork and repository made is written.
     *
     * @return The file beside the answers.
     */
    public Path calls() {
        return calls(answers);
    }

    private static Path calls(final Path answers) {
        return answers.resolveSibling(CALLS);
    }

    /** Every call written so far, in order. */
    private List<Map<?, ?>> called() {
        return lines(calls(answers));
    }

    /** A call's line: its name and the account it went out under, never the token. */
    private Map<String, Object> call(final String name, final ForgeAccess access) {
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("call", name);
        line.put("account", postingAccount(access, reviews(access)));
        return line;
    }

    private void record(final Map<String, Object> line, final ForgeReviewRefused.Reason lost) {
        try {
            Files.writeString(
                    calls(answers),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ForgeReviewRefused(lost);
        }
    }

    /** The login the lent token stands for: the one {@code accounts} names, else postedAs's. */
    private String postingAccount(final ForgeAccess access, final Map<?, ?> review) {
        return text(postingAs(access, review).get("porelo/forgeAccountName"));
    }

    private static @Nullable String host(final String address) {
        if (address.contains("://")) {
            return java.net.URI.create(address).getHost();
        }
        final int colon = address.indexOf(':');
        return colon <= 0 ? null : address.substring(address.lastIndexOf('@', colon) + 1, colon);
    }

    @Override
    public String head(final Target target, final String branch) {
        final Map<?, ?> read = read(target);
        if (!(read.get("heads") instanceof Map<?, ?> heads)) {
            return "";
        }
        // Two repositories of one task have a branch of one name.
        final Object head =
                heads.get(target.upstream()) instanceof Map<?, ?> own
                        ? own.get(branch)
                        : heads.get(branch);
        return head == null ? "" : String.valueOf(head);
    }

    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        final Map<?, ?> read = read(target);
        if (!(read.get("builds") instanceof Map<?, ?> builds)
                || !(builds.get(commit) instanceof Map<?, ?> build)) {
            return Build.unknown("no build of " + commit);
        }
        final String verdict = text(build.get("verdict"));
        final boolean done =
                List.of(Build.SUCCESS, Build.FAILURE, Build.CANCELLED).contains(verdict);
        final List<Build.Job> jobs = new ArrayList<>();
        if (done && build.get("jobs") instanceof List<?> listed) {
            for (final Object each : listed) {
                if (each instanceof Map<?, ?> job) {
                    final String result = text(job.get("result"));
                    final Object log =
                            logs == Build.Logs.ALL
                                            || (logs == Build.Logs.FAILURE
                                                    && "failure".equals(result))
                                    ? job.get("log")
                                    : null;
                    jobs.add(
                            log == null
                                    ? new Build.Job(text(job.get("name")), result)
                                    : new Build.Job(
                                            text(job.get("name")),
                                            result,
                                            String.valueOf(log).getBytes(StandardCharsets.UTF_8)));
                }
            }
        }
        // Every run at every answer, done or not: the tile names each while it runs.
        final List<Build.Run> runs = new ArrayList<>();
        if (build.get("runs") instanceof List<?> named) {
            for (final Object each : named) {
                if (each instanceof Map<?, ?> run) {
                    runs.add(new Build.Run(text(run.get("name")), text(run.get("result"))));
                }
            }
        }
        return new Build(verdict, jobs, text(build.get("detail")), runs);
    }

    @Override
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        if (!(review(access, url).get("facts") instanceof Map<?, ?> facts)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        }
        final Map<String, Object> wire = new LinkedHashMap<>();
        facts.forEach((key, value) -> wire.put(String.valueOf(key), value));
        if ("open".equals(wire.get("state")) && closed(url)) {
            wire.put("state", "closed");
            wire.put("decidedAt", CLOSED_AT.toString());
        }
        if (!wire.containsKey("account")) {
            // The account a post goes out under, so the facts and the pages name one account.
            final Map<String, Object> as = postingAs(access, review(access, url));
            wire.put(
                    "account",
                    Map.of(
                            "id",
                            text(as.get("porelo/forgeAccountId")),
                            "login",
                            text(as.get("porelo/forgeAccountName"))));
        }
        return new ReviewFacts(
                text(wire.get("repository")),
                text(wire.get("head")),
                text(wire.get("base")),
                text(wire.get("mergeBase")),
                stateOf(wire),
                Boolean.TRUE.equals(wire.get("approved")),
                optional(wire, "mergeCommit"),
                optional(wire, "mergedHead"),
                time(wire, "decidedAt"),
                wire.get("account") instanceof Map<?, ?> account
                        ? new ReviewFacts.Account(
                                text(account.get("id")), text(account.get("login")))
                        : null,
                opening(wire),
                number(url));
    }

    private static PullRequest pullRequest(
            final Map<?, ?> read, final Object url, final boolean opened) {
        final String address = String.valueOf(url);
        return new PullRequest(address, saidNumber(read, address), opened);
    }

    /** The number of a pull request opened or found, unless the answers leave it out. */
    private static @Nullable Long saidNumber(final Map<?, ?> read, final String url) {
        return read.get("leaveOut") instanceof List<?> left && left.contains("number")
                ? null
                : number(url);
    }

    /** The number this forge's addresses end in; {@code null} for an address that has none. */
    private static @Nullable Long number(final String url) {
        final String last = url.substring(url.lastIndexOf('/') + 1);
        return last.matches("[1-9][0-9]{0,17}") ? Long.valueOf(last) : null;
    }

    /** What the answers say of a pull request's opening. */
    private static PullRequestOpening opening(final Map<?, ?> row) {
        return new PullRequestOpening(
                optional(row, "author"),
                optional(row, "authorId"),
                optional(row, "branch"),
                optional(row, "sourceOwner"),
                optional(row, "baseBranch"),
                time(row, "openedAt"));
    }

    private static @Nullable String optional(final Map<?, ?> map, final String name) {
        final Object value = map.get(name);
        return value == null ? null : String.valueOf(value);
    }

    private static @Nullable Instant time(final Map<?, ?> map, final String name) {
        final String value = optional(map, name);
        return value == null ? null : Instant.parse(value);
    }

    /** The account the lent token posts as: the one {@code accounts} names, else postedAs's. */
    private Map<String, Object> postingAs(final ForgeAccess access, final Map<?, ?> review) {
        final Map<String, Object> as = postedAs(review);
        final Object named = accounts(access).get(tokenKey(access.token()));
        if (named instanceof Map<?, ?> account) {
            as.putAll(copy(account));
        }
        return as;
    }

    @Override
    public @Nullable FoundPullRequest pullRequestOf(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String from) {
        final Map<?, ?> read = reviews(access);
        final String key = from == null ? branch : from + ":" + branch;
        if (!(read.get("openPullRequests") instanceof Map<?, ?> open) || open.get(key) == null) {
            return null;
        }
        final String url = String.valueOf(open.get(key));
        return new FoundPullRequest(url, saidNumber(read, url));
    }

    @Override
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        final List<Map<String, Object>> pages = conversation(review(access, url), url);
        final int index;
        try {
            index = cursor == null ? 0 : Integer.parseInt(cursor);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("the stub's cursors are page numbers", ex);
        }
        if (index < 0 || index >= pages.size()) {
            throw new IllegalArgumentException("the stub has no page " + index + " of " + url);
        }
        return ConversationPage.of(
                Json.write(pages.get(index)),
                index + 1 < pages.size() ? Integer.toString(index + 1) : null);
    }

    @Override
    public synchronized String post(
            final ForgeAccess access,
            final String url,
            final String document,
            final boolean opens) {
        final Map<?, ?> review = review(access, url);
        final Map<String, Object> result = onlyResult(document);
        final Map<String, Object> properties = properties(result);
        final Object replyTo = properties.get("porelo/replyTo");
        final String thread;
        if (replyTo == null) {
            thread =
                    Long.toString(
                            FIRST_THREAD
                                    + posted().stream()
                                            .filter(each -> each.containsKey("document"))
                                            .count());
        } else {
            thread = String.valueOf(replyTo);
            if (!threads(conversation(review, url)).contains(thread)) {
                throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD);
            }
        }
        final Map<String, Object> as = postingAs(access, review);
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("url", url);
        line.put("thread", thread);
        // The account it went out under, as the forge would show it; never the token.
        line.put("account", text(as.get("porelo/forgeAccountName")));
        line.put("accountId", text(as.get("porelo/forgeAccountId")));
        // Fixed when posted, so every page written later carries the same guid for it.
        line.put("guid", UUID.randomUUID().toString());
        line.put("document", Json.parseExact(document));
        try {
            Files.writeString(
                    posts(),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            // Not written where the conversation is read from: the post did not happen.
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        return thread;
    }

    /**
     * Resolves a thread the conversation holds as one line beside the posts, which every page
     * written afterwards shows; a thread already resolved is done and writes nothing again.
     */
    @Override
    public synchronized void resolve(
            final ForgeAccess access, final String url, final String thread) {
        final Map<?, ?> review = review(access, url);
        final List<Map<String, Object>> pages = conversation(review, url);
        if (!threads(pages).contains(thread)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD);
        }
        if ("resolved".equals(stateOf(pages, thread))) {
            return;
        }
        final Map<String, Object> as = postingAs(access, review);
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("url", url);
        line.put("resolve", thread);
        // The account it was resolved as, as the forge would show it; never the token.
        line.put("account", text(as.get("porelo/forgeAccountName")));
        line.put("accountId", text(as.get("porelo/forgeAccountId")));
        try {
            Files.writeString(
                    posts(),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            // Not written where the conversation is read from: the thread stays open.
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
    }

    /**
     * Returns where each post is written.
     *
     * @return The file beside the answers.
     */
    public Path posts() {
        return answers.resolveSibling(POSTS);
    }

    /** The answers for the review calls, after the review refusal and the token. */
    private Map<?, ?> reviews(final ForgeAccess access) {
        final Object parsed;
        try {
            parsed = Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        if (!(parsed instanceof Map<?, ?> read)) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        if (read.get("reviewRefuse") instanceof Map<?, ?> refuse) {
            final ForgeReviewRefused.Reason reason =
                    ForgeReviewRefused.Reason.valueOf(text(refuse.get("reason")));
            throw switch (reason) {
                case RATE_LIMITED ->
                        ForgeReviewRefused.rateLimited(
                                refuse.get("retryAfter") instanceof Number number
                                        ? number.longValue()
                                        : 0);
                case NOT_IN_PROFILE -> ForgeReviewRefused.notInProfile(text(refuse.get("field")));
                default -> new ForgeReviewRefused(reason);
            };
        }
        if (read.get("token") != null && !text(read.get("token")).equals(access.token())) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
        }
        return read;
    }

    /** The account a post goes out under unless its token stands for another. */
    private static Map<String, Object> postedAs(final Map<?, ?> review) {
        final Map<String, Object> postedAs = new LinkedHashMap<>();
        postedAs.put("porelo/sourceKind", "forge-account");
        postedAs.put("porelo/forgeAccountId", ACCOUNT_ID);
        postedAs.put("porelo/forgeAccountName", ACCOUNT_NAME);
        if (review.get("postedAs") instanceof Map<?, ?> named) {
            postedAs.putAll(copy(named));
        }
        return postedAs;
    }

    /** The accounts the answers say tokens stand for; none when they name none. */
    private Map<?, ?> accounts(final ForgeAccess access) {
        return reviews(access).get(ACCOUNTS) instanceof Map<?, ?> accounts ? accounts : Map.of();
    }

    private Map<?, ?> review(final ForgeAccess access, final String url) {
        if (reviews(access).get("reviews") instanceof Map<?, ?> reviews
                && reviews.get(url) instanceof Map<?, ?> review) {
            return review;
        }
        throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
    }

    /** The pages the answers hold, each post to this pull request joining the last one. */
    private List<Map<String, Object>> conversation(final Map<?, ?> review, final String url) {
        final List<Map<String, Object>> pages = new ArrayList<>();
        if (review.get("pages") instanceof List<?> listed) {
            for (final Object each : listed) {
                if (each instanceof Map<?, ?> page) {
                    pages.add(copy(page));
                }
            }
        }
        if (pages.isEmpty()) {
            throw new IllegalArgumentException("the stub's answers hold no page of " + url);
        }
        final List<Object> added = new ArrayList<>();
        final Map<String, Object> postedAs = postedAs(review);
        final Set<String> resolved = new HashSet<>();
        for (final Map<?, ?> post : posted()) {
            if (url.equals(post.get("url")) && post.get("resolve") instanceof String thread) {
                resolved.add(thread);
            }
        }
        for (final Map<?, ?> post : posted()) {
            if (url.equals(post.get("url")) && post.get("document") instanceof Map<?, ?> doc) {
                final Map<String, Object> result = onlyResult(Json.write(doc));
                final Map<String, Object> properties = properties(result);
                final String thread = text(post.get("thread"));
                properties.put("porelo/threadId", thread);
                properties.put("porelo/threadState", stateOf(pages, thread));
                properties.putAll(outdated(pages, thread));
                properties.putAll(postedAs);
                if (post.get("account") instanceof String name
                        && post.get("accountId") instanceof String id) {
                    properties.put("porelo/forgeAccountName", name);
                    properties.put("porelo/forgeAccountId", id);
                }
                result.put("guid", text(post.get("guid")));
                added.add(result);
            }
        }
        attach(pages.getLast(), added);
        dated(pages);
        resolved(pages, resolved);
        final List<Map<String, Object>> spilled = new ArrayList<>();
        for (final Map<String, Object> page : pages) {
            spilled.addAll(spill(page));
        }
        return spilled;
    }

    /** Shows every result of a resolved thread as resolved, as a forge's page does. */
    private static void resolved(final List<Map<String, Object>> pages, final Set<String> threads) {
        if (threads.isEmpty()) {
            return;
        }
        for (final Map<String, Object> page : pages) {
            final List<Object> results = new ArrayList<>();
            for (final Object each : results(page)) {
                if (each instanceof Map<?, ?> given) {
                    final Map<String, Object> result = copy(given);
                    final Map<String, Object> properties = properties(result);
                    if (threads.contains(text(properties.get("porelo/threadId")))) {
                        properties.put("porelo/threadState", "resolved");
                    }
                    results.add(result);
                } else {
                    results.add(each);
                }
            }
            attach(page, results, true);
        }
    }

    /**
     * Gives each {@code forge-account} result without a time the stub's own, by its place in the
     * conversation, so every page holds to the profile; a time the answers give stays.
     */
    private static void dated(final List<Map<String, Object>> pages) {
        long place = 0;
        for (final Map<String, Object> page : pages) {
            final List<Object> results = new ArrayList<>();
            for (final Object each : results(page)) {
                if (each instanceof Map<?, ?> given) {
                    final Map<String, Object> result = copy(given);
                    final Map<String, Object> properties = properties(result);
                    if ("forge-account".equals(properties.get("porelo/sourceKind"))
                            && !properties.containsKey("porelo/createdAt")) {
                        properties.put(
                                "porelo/createdAt", FIRST_CREATED_AT.plusSeconds(place).toString());
                    }
                    results.add(result);
                } else {
                    results.add(each);
                }
                place++;
            }
            attach(page, results, true);
        }
    }

    /**
     * Splits a page past {@link ReviewProtocol#MOST_PAGE_RESULTS} results or {@link
     * ReviewProtocol#MOST_PAGE_BYTES} into pages within both, in order, each its run's copy.
     */
    private static List<Map<String, Object>> spill(final Map<String, Object> page) {
        final List<?> results = results(page);
        final Map<String, Object> empty = copy(page);
        attach(empty, List.of(), true);
        final int bare = bytes(empty);
        final List<Map<String, Object>> pages = new ArrayList<>();
        List<Object> held = new ArrayList<>();
        int size = bare;
        for (final Object result : results) {
            final int more = bytes(result) + (held.isEmpty() ? 0 : 1);
            if (!held.isEmpty()
                    && (held.size() == ReviewProtocol.MOST_PAGE_RESULTS
                            || size + more > ReviewProtocol.MOST_PAGE_BYTES)) {
                pages.add(withResults(empty, held));
                held = new ArrayList<>();
                size = bare;
            }
            size += bytes(result) + (held.isEmpty() ? 0 : 1);
            held.add(result);
        }
        pages.add(withResults(empty, held));
        return pages;
    }

    private static Map<String, Object> withResults(
            final Map<String, Object> empty, final List<Object> results) {
        final Map<String, Object> page = copy(empty);
        attach(page, results, true);
        return page;
    }

    private static int bytes(final Object json) {
        return Json.write(json).getBytes(StandardCharsets.UTF_8).length;
    }

    /** Every post written so far, in order. */
    private List<Map<?, ?>> posted() {
        return lines(posts());
    }

    /** Every JSON line of a file the stub writes, in order; none when it is not there. */
    private static List<Map<?, ?>> lines(final Path file) {
        if (!Files.exists(file)) {
            return List.of();
        }
        final List<Map<?, ?>> posted = new ArrayList<>();
        try {
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && Json.parseExact(line) instanceof Map<?, ?> post) {
                    posted.add(post);
                }
            }
        } catch (IOException ex) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        return posted;
    }

    /** The one result of a submission; anything else is not what the contract writes. */
    private static Map<String, Object> onlyResult(final String document) {
        final Object parsed;
        try {
            parsed = Json.parseExact(document);
        } catch (JsonException ex) {
            throw ForgeReviewRefused.notInProfile("document");
        }
        if (parsed instanceof Map<?, ?> submission
                && submission.get("runs") instanceof List<?> runs
                && runs.size() == 1
                && runs.getFirst() instanceof Map<?, ?> run
                && run.get("results") instanceof List<?> results
                && results.size() == 1
                && results.getFirst() instanceof Map<?, ?> result) {
            return copy(result);
        }
        throw ForgeReviewRefused.notInProfile("runs[0].results");
    }

    private static Map<String, Object> properties(final Map<String, Object> result) {
        final Map<String, Object> properties =
                result.get("properties") instanceof Map<?, ?> given
                        ? copy(given)
                        : new LinkedHashMap<>();
        result.put("properties", properties);
        return properties;
    }

    /** Adds results to a page's run, which the copy of the answers holds. */
    private static void attach(final Map<String, Object> page, final List<Object> added) {
        attach(page, added, false);
    }

    /** Adds results to a page's run, or sets them in place of those it holds. */
    private static void attach(
            final Map<String, Object> page, final List<Object> added, final boolean replace) {
        if (!(page.get("runs") instanceof List<?> runs)
                || runs.isEmpty()
                || !(runs.getFirst() instanceof Map<?, ?> first)) {
            throw new IllegalArgumentException("a page of the stub's answers holds no run");
        }
        final Map<String, Object> run = copy(first);
        final List<Object> results = replace ? new ArrayList<>() : new ArrayList<>(results(page));
        results.addAll(added);
        run.put("results", results);
        final List<Object> copied = new ArrayList<>(runs);
        copied.set(0, run);
        page.put("runs", copied);
    }

    private static List<?> results(final Map<String, Object> page) {
        return page.get("runs") instanceof List<?> runs
                        && !runs.isEmpty()
                        && runs.getFirst() instanceof Map<?, ?> run
                        && run.get("results") instanceof List<?> results
                ? results
                : List.of();
    }

    private static Set<String> threads(final List<Map<String, Object>> pages) {
        final Set<String> threads = new HashSet<>();
        for (final Map<String, Object> page : pages) {
            for (final Object each : results(page)) {
                if (each instanceof Map<?, ?> result
                        && result.get("properties") instanceof Map<?, ?> properties
                        && properties.get("porelo/threadId") != null) {
                    threads.add(text(properties.get("porelo/threadId")));
                }
            }
        }
        return threads;
    }

    /** A thread's state as its earliest result says; a new thread is open. */
    private static String stateOf(final List<Map<String, Object>> pages, final String thread) {
        for (final Map<String, Object> page : pages) {
            for (final Object each : results(page)) {
                if (each instanceof Map<?, ?> result
                        && result.get("properties") instanceof Map<?, ?> properties
                        && thread.equals(text(properties.get("porelo/threadId")))
                        && properties.get("porelo/threadState") != null) {
                    return text(properties.get("porelo/threadState"));
                }
            }
        }
        return "open";
    }

    /** An outdated thread's mark as its earliest marked result carries it; empty for any other. */
    private static Map<String, Object> outdated(
            final List<Map<String, Object>> pages, final String thread) {
        for (final Map<String, Object> page : pages) {
            for (final Object each : results(page)) {
                if (each instanceof Map<?, ?> result
                        && result.get("properties") instanceof Map<?, ?> properties
                        && thread.equals(text(properties.get("porelo/threadId")))
                        && Boolean.TRUE.equals(properties.get("porelo/outdated"))) {
                    return Map.of(
                            "porelo/outdated",
                            true,
                            "porelo/originalRevisionId",
                            text(properties.get("porelo/originalRevisionId")));
                }
            }
        }
        return Map.of();
    }

    private static Map<String, Object> copy(final Map<?, ?> map) {
        final Map<String, Object> copied = new LinkedHashMap<>();
        map.forEach((key, value) -> copied.put(String.valueOf(key), value));
        return copied;
    }

    private Map<?, ?> read(final Target target) {
        final Object parsed;
        try {
            parsed = Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new BuildRefused(
                    BuildRefused.Reason.UNREACHABLE, "the stub has no answers at " + answers);
        }
        if (!(parsed instanceof Map<?, ?> read)) {
            throw new BuildRefused(
                    BuildRefused.Reason.UNREACHABLE, answers + " is not a JSON object");
        }
        if (read.get("refuse") instanceof Map<?, ?> refuse) {
            throw new BuildRefused(
                    BuildRefused.Reason.valueOf(text(refuse.get("reason"))),
                    text(refuse.get("detail")),
                    refuse.get("retryAfter") instanceof Number number ? number.longValue() : 0);
        }
        if (read.get("token") != null && !text(read.get("token")).equals(target.token())) {
            throw new BuildRefused(
                    BuildRefused.Reason.CREDENTIAL_REFUSED, "the stub was given another token");
        }
        return read;
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
