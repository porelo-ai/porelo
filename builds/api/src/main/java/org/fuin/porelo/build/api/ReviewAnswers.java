package org.fuin.porelo.build.api;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.adapter.review.AccountAnswer;
import org.fuin.porelo.contracts.adapter.review.AccountRequest;
import org.fuin.porelo.contracts.adapter.review.ApproveAnswer;
import org.fuin.porelo.contracts.adapter.review.ApproveRequest;
import org.fuin.porelo.contracts.adapter.review.CloseAnswer;
import org.fuin.porelo.contracts.adapter.review.CloseRequest;
import org.fuin.porelo.contracts.adapter.review.CommentsAnswer;
import org.fuin.porelo.contracts.adapter.review.CommentsRequest;
import org.fuin.porelo.contracts.adapter.review.CredentialRefused;
import org.fuin.porelo.contracts.adapter.review.ForkAnswer;
import org.fuin.porelo.contracts.adapter.review.ForkRequest;
import org.fuin.porelo.contracts.adapter.review.HeadMoved;
import org.fuin.porelo.contracts.adapter.review.MergeAnswer;
import org.fuin.porelo.contracts.adapter.review.MergeRequest;
import org.fuin.porelo.contracts.adapter.review.NoAccount;
import org.fuin.porelo.contracts.adapter.review.NoSuchPullRequest;
import org.fuin.porelo.contracts.adapter.review.NoSuchRepository;
import org.fuin.porelo.contracts.adapter.review.NoSuchThread;
import org.fuin.porelo.contracts.adapter.review.NotInProfile;
import org.fuin.porelo.contracts.adapter.review.OpenPullRequestAnswer;
import org.fuin.porelo.contracts.adapter.review.OpenPullRequestRequest;
import org.fuin.porelo.contracts.adapter.review.PostAnswer;
import org.fuin.porelo.contracts.adapter.review.PostRequest;
import org.fuin.porelo.contracts.adapter.review.PullRequestAnswer;
import org.fuin.porelo.contracts.adapter.review.PullRequestOfAnswer;
import org.fuin.porelo.contracts.adapter.review.PullRequestOfRequest;
import org.fuin.porelo.contracts.adapter.review.PullRequestRequest;
import org.fuin.porelo.contracts.adapter.review.PullRequestsAnswer;
import org.fuin.porelo.contracts.adapter.review.PullRequestsRequest;
import org.fuin.porelo.contracts.adapter.review.RateLimited;
import org.fuin.porelo.contracts.adapter.review.ResolveAnswer;
import org.fuin.porelo.contracts.adapter.review.ResolveRequest;
import org.fuin.porelo.contracts.adapter.review.ReviewServer;
import org.fuin.porelo.contracts.adapter.review.SignInAnswer;
import org.fuin.porelo.contracts.adapter.review.SignInRequest;
import org.fuin.porelo.contracts.adapter.review.Unreachable;
import org.fuin.porelo.contracts.adapter.review.WriteOutcomeUnknown;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Answers the review contract from an adapter's reader. */
final class ReviewAnswers implements ReviewServer {

    private final ReviewReader reader;

    private final AdapterDescription description;

    /**
     * Constructor.
     *
     * @param reader What answers.
     * @param description The adapter's describe, which says whether a post may open a thread or
     *     answer one.
     */
    ReviewAnswers(final ReviewReader reader, final AdapterDescription description) {
        this.reader = reader;
        this.description = description;
    }

    @Override
    public AccountAnswer account(final Call<AccountRequest> call) {
        final AccountRequest asked = call.request();
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        final ReviewAccount account = answering(access, () -> reader.account(access));
        return new AccountAnswer(account.id(), account.login());
    }

    @Override
    public SignInAnswer signIn(final Call<SignInRequest> call) {
        final SignInRequest asked = call.request();
        return ForgeMapper.grant(
                Dispatch.answering(
                        null,
                        ReviewAnswers::refusal,
                        () -> reader.signIn(asked.api(), asked.clientId())));
    }

    @Override
    public PullRequestAnswer pullRequest(final Call<PullRequestRequest> call) {
        final PullRequestRequest asked = call.request();
        final String url = Parameters.required(asked.url(), "url");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        return ForgeMapper.facts(answering(access, () -> reader.pullRequest(access, url)));
    }

    @Override
    public PullRequestOfAnswer pullRequestOf(final Call<PullRequestOfRequest> call) {
        final PullRequestOfRequest asked = call.request();
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        final String upstream = upstream(asked.upstream(), access);
        final String branch = Parameters.required(asked.branch(), "branch");
        final String from = Parameters.optional(asked.from(), "from");
        final @Nullable FoundPullRequest found =
                ReviewAnswers.<@Nullable FoundPullRequest>answering(
                        access, () -> reader.pullRequestOf(access, upstream, branch, from));
        return found == null
                ? new PullRequestOfAnswer(null, null)
                : new PullRequestOfAnswer(found.url(), found.number());
    }

    @Override
    public CommentsAnswer comments(final Call<CommentsRequest> call) {
        final CommentsRequest asked = call.request();
        final String url = Parameters.required(asked.url(), "url");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        final ConversationPage page =
                answering(access, () -> reader.comments(access, url, asked.cursor()));
        return new CommentsAnswer(
                new String(page.document(), StandardCharsets.UTF_8), page.cursor());
    }

    @Override
    public OpenPullRequestAnswer openPullRequest(final Call<OpenPullRequestRequest> call) {
        final OpenPullRequestRequest asked = call.request();
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        final String upstream = upstream(asked.upstream(), access);
        final String branch = Parameters.required(asked.branch(), "branch");
        final String from = Parameters.optional(asked.from(), "from");
        final String body = written(asked.body(), "body");
        final PullRequest opened =
                answering(
                        access,
                        () -> reader.open(access, upstream, branch, asked.title(), from, body));
        return new OpenPullRequestAnswer(opened.url(), opened.opened(), opened.number());
    }

    @Override
    public PostAnswer post(final Call<PostRequest> call) {
        final PostRequest asked = call.request();
        description.requireServes(
                ForgeContracts.REVIEW.service(),
                ForgeContracts.REVIEW.function(asked.opens() ? "thread-open" : "comment").name());
        final String url = Parameters.required(asked.url(), "url");
        final String document = Parameters.required(asked.document(), "document");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        return new PostAnswer(
                answering(access, () -> reader.post(access, url, document, asked.opens())));
    }

    @Override
    public ResolveAnswer resolve(final Call<ResolveRequest> call) {
        final ResolveRequest asked = call.request();
        final String url = Parameters.required(asked.url(), "url");
        final String thread = Parameters.required(asked.thread(), "thread");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        return answering(
                access,
                () -> {
                    reader.resolve(access, url, thread);
                    return new ResolveAnswer();
                });
    }

    @Override
    public ApproveAnswer approve(final Call<ApproveRequest> call) {
        final ApproveRequest asked = call.request();
        final String url = Parameters.required(asked.url(), "url");
        final String head = Parameters.required(asked.head(), "head");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        return answering(
                access,
                () -> {
                    reader.approve(access, url, head);
                    return new ApproveAnswer();
                });
    }

    @Override
    public MergeAnswer merge(final Call<MergeRequest> call) {
        final MergeRequest asked = call.request();
        final String url = Parameters.required(asked.url(), "url");
        final String head = Parameters.required(asked.head(), "head");
        final ForgeAccess access = Parameters.access(asked.api(), asked.token());
        return new MergeAnswer(answering(access, () -> reader.merge(access, url, head)));
    }

    @Override
    public PullRequestsAnswer pullRequests(final Call<PullRequestsRequest> call) {
        final PullRequestsRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String upstream = upstream(asked.upstream(), access);
        final ReviewFacts.State state = ForgeMapper.state(asked.state());
        final String author = Parameters.optional(asked.author(), "author");
        final String cursor = Parameters.optional(asked.cursor(), "cursor");
        final PullRequestPage page =
                answering(
                        access, () -> reader.pullRequests(access, upstream, state, author, cursor));
        final List<org.fuin.porelo.contracts.adapter.review.PullRequestRow> rows =
                new ArrayList<>();
        for (final PullRequestRow row : page.pullRequests()) {
            if (row.number() <= 0) {
                throw new Failed("The adapter answered a pull request number that is not positive");
            }
            rows.add(ForgeMapper.row(row));
        }
        return new PullRequestsAnswer(rows, page.cursor());
    }

    @Override
    public CloseAnswer close(final Call<CloseRequest> call) {
        final CloseRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String url = Parameters.required(asked.url(), "url");
        final String comment = written(asked.comment(), "comment");
        return answering(
                access,
                () -> {
                    reader.close(access, url, comment);
                    return new CloseAnswer();
                });
    }

    @Override
    public ForkAnswer fork(final Call<ForkRequest> call) {
        final ForkRequest asked = call.request();
        final ForgeAccess access = Parameters.accessAt(asked.api(), asked.token());
        final String upstream = upstream(asked.upstream(), access);
        final ForkedRepository fork = answering(access, () -> reader.fork(access, upstream));
        return new ForkAnswer(Dispatch.https(fork.repository()), fork.forked());
    }

    /**
     * The repository a call names, refused as {@code Failed} before the reader is asked when it
     * lies on another host than the call's api, so the lent token never reaches another host.
     */
    private static String upstream(final String given, final ForgeAccess access) {
        final String upstream = Parameters.required(given, "upstream");
        if (!AdapterText.sameHost(access.api(), upstream)) {
            throw new Failed("The upstream lies on another host than api");
        }
        return upstream;
    }

    /** A body or a comment, held to the rules of a post's document: UTF-8, at most 1 MiB. */
    private static @Nullable String written(final @Nullable String given, final String name) {
        final String text = Parameters.optional(given, name);
        if (text != null && !AdapterText.isWritable(text)) {
            throw new InvalidParameter(name);
        }
        return text;
    }

    private static <T extends @Nullable Object> T answering(
            final ForgeAccess access, final Supplier<T> call) {
        return Dispatch.answering(access.token(), ReviewAnswers::refusal, call);
    }

    private static @Nullable ContractException refusal(final RuntimeException failure) {
        if (!(failure instanceof ForgeReviewRefused refused)) {
            return null;
        }
        return switch (refused.reason()) {
            case RATE_LIMITED -> new RateLimited(refused.retryAfterSeconds());
            case CREDENTIAL_REFUSED -> new CredentialRefused();
            case NO_ACCOUNT -> new NoAccount();
            case NO_SUCH_PULL_REQUEST -> new NoSuchPullRequest();
            case NO_SUCH_THREAD -> new NoSuchThread();
            case NO_SUCH_REPOSITORY -> new NoSuchRepository();
            case UNREACHABLE -> new Unreachable();
            case WRITE_OUTCOME_UNKNOWN -> new WriteOutcomeUnknown();
            case NOT_IN_PROFILE -> new NotInProfile(refused.field());
            case HEAD_MOVED -> new HeadMoved(refused.field());
        };
    }
}
