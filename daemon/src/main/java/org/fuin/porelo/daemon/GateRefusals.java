package org.fuin.porelo.daemon;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.gate.ApprovalBranch;
import org.fuin.porelo.app.gate.SourcesNotReleased;
import org.fuin.porelo.app.model.HostPullRequestReader;
import org.fuin.porelo.app.model.NeedMaps;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.contracts.daemon.common.CredentialHolder;
import org.fuin.porelo.contracts.daemon.common.CredentialInstance;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.Need;
import org.fuin.porelo.contracts.daemon.common.NoPullRequest;
import org.fuin.porelo.contracts.daemon.common.NoSuchPullRequest;
import org.fuin.porelo.contracts.daemon.common.NotTheTasksPush;
import org.fuin.porelo.contracts.daemon.common.PlaceUnreadable;
import org.fuin.porelo.contracts.daemon.common.SourcePush;
import org.fuin.porelo.contracts.daemon.common.UnknownForge;
import org.fuin.porelo.contracts.daemon.common.UpstreamUnreadable;
import org.fuin.porelo.contracts.daemon.gate.AlreadyDecided;
import org.fuin.porelo.contracts.daemon.gate.AlreadyUpstream;
import org.fuin.porelo.contracts.daemon.gate.AnchorOutsideBlob;
import org.fuin.porelo.contracts.daemon.gate.BranchCheckedOut;
import org.fuin.porelo.contracts.daemon.gate.BranchExists;
import org.fuin.porelo.contracts.daemon.gate.BranchMoved;
import org.fuin.porelo.contracts.daemon.gate.BranchRefused;
import org.fuin.porelo.contracts.daemon.gate.CentralPushRefused;
import org.fuin.porelo.contracts.daemon.gate.CentralPushUncertain;
import org.fuin.porelo.contracts.daemon.gate.CentralTokenRefused;
import org.fuin.porelo.contracts.daemon.gate.CentralVaultShut;
import org.fuin.porelo.contracts.daemon.gate.CursorRefused;
import org.fuin.porelo.contracts.daemon.gate.DigestChanged;
import org.fuin.porelo.contracts.daemon.gate.FixOutsideAnchor;
import org.fuin.porelo.contracts.daemon.gate.HeadNotInGate;
import org.fuin.porelo.contracts.daemon.gate.HostPullRequestsRefused;
import org.fuin.porelo.contracts.daemon.gate.HostPushRefused;
import org.fuin.porelo.contracts.daemon.gate.HostPushTokenUnavailable;
import org.fuin.porelo.contracts.daemon.gate.IdReused;
import org.fuin.porelo.contracts.daemon.gate.Lapsed;
import org.fuin.porelo.contracts.daemon.gate.MergeConflict;
import org.fuin.porelo.contracts.daemon.gate.MergeCredentialMissing;
import org.fuin.porelo.contracts.daemon.gate.MergePushRefused;
import org.fuin.porelo.contracts.daemon.gate.MergeTooLarge;
import org.fuin.porelo.contracts.daemon.gate.MissingCentralToken;
import org.fuin.porelo.contracts.daemon.gate.MissingHostForgeToken;
import org.fuin.porelo.contracts.daemon.gate.MovedSinceReview;
import org.fuin.porelo.contracts.daemon.gate.NewerPushWaits;
import org.fuin.porelo.contracts.daemon.gate.NoAuthor;
import org.fuin.porelo.contracts.daemon.gate.NoSigningKey;
import org.fuin.porelo.contracts.daemon.gate.NoSuchItem;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.gate.NoSuchThread;
import org.fuin.porelo.contracts.daemon.gate.NotARegularFile;
import org.fuin.porelo.contracts.daemon.gate.NotTheProjectsRepository;
import org.fuin.porelo.contracts.daemon.gate.NothingToPush;
import org.fuin.porelo.contracts.daemon.gate.OldSideFix;
import org.fuin.porelo.contracts.daemon.gate.PreparationGone;
import org.fuin.porelo.contracts.daemon.gate.PushRefused;
import org.fuin.porelo.contracts.daemon.gate.SigningFailed;
import org.fuin.porelo.contracts.daemon.gate.SourcePushRefused;
import org.fuin.porelo.contracts.daemon.gate.TextRefused;
import org.fuin.porelo.contracts.daemon.gate.TooLarge;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.MergeRefused;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewRefusal;
import org.jspecify.annotations.Nullable;

/**
 * The errors the gate's methods answer with, each spelled in one place from what the gate's code
 * refused.
 */
final class GateRefusals {

    /** What stores the host's forge token; without a forge on the host it does nothing. */
    private static final List<String> STORE_HOST_TOKEN =
            List.of("porelo", "host", "forge-token", "--if-forge");

    private GateRefusals() {}

    /**
     * A push the forge or the upstream refused, with what it said.
     *
     * @param ex The refusal.
     * @return The error with its details.
     */
    static PushRefused pushRefused(final org.fuin.porelo.app.model.PushRefused ex) {
        final Map<String, Object> details = ex.details();
        return new PushRefused(
                text(details, "outcome"),
                text(details, "address"),
                text(details, "source"),
                text(details, "id"),
                text(details, "fingerprint"),
                text(details, "forge"),
                texts(details, "command"),
                text(details, "message"));
    }

    /**
     * An approval some of the task's source repositories did not get.
     *
     * @param name The push.
     * @param ex The refusal.
     * @return The error with what each source got.
     */
    static SourcePushRefused sourcesNotReleased(final String name, final SourcesNotReleased ex) {
        return new SourcePushRefused(name, sources(ex.sources()));
    }

    /**
     * What an approval put into each source repository.
     *
     * @param pushes The releases.
     * @return Them, as the contract has them.
     */
    static List<SourcePush> sources(final List<SourceReleases.Push> pushes) {
        return pushes.stream()
                .map(
                        push ->
                                SourcePush.builder()
                                        .directory(push.directory())
                                        .address(push.address())
                                        .branch(push.branch())
                                        .state(
                                                push.state()
                                                        .name()
                                                        .toLowerCase(java.util.Locale.ROOT))
                                        .commit(push.commit())
                                        .at(push.at())
                                        .detail(push.detail())
                                        .build())
                .toList();
    }

    /**
     * A branch that holds work the approved commit did not grow from.
     *
     * @param ex The refusal.
     * @return The error naming the branch and its head.
     */
    static BranchExists branchExists(final GateException.BranchExists ex) {
        return new BranchExists(ex.branch(), ex.at());
    }

    /**
     * Names a branch that moved at the upstream since the work was put on it.
     *
     * @param ex The gate's refusal.
     * @return The error.
     */
    static BranchMoved branchMoved(final GateException.BranchMoved ex) {
        return new BranchMoved(ex.branch(), ex.now());
    }

    /**
     * A branch the checkout, or a worktree of it, has checked out.
     *
     * @param ex The refusal.
     * @return The error naming the branch and where it is checked out.
     */
    static BranchCheckedOut branchCheckedOut(final GateException.BranchCheckedOut ex) {
        return new BranchCheckedOut(ex.branch(), ex.checkout());
    }

    /**
     * A branch the project's pattern does not accept.
     *
     * @param ex The refusal.
     * @return The error naming the branch and the pattern.
     */
    static BranchRefused branchRefused(final ApprovalBranch.Refused ex) {
        return new BranchRefused(ex.branch(), ex.pattern());
    }

    /**
     * A reject whose reviewed commit no longer waits under the name: nothing was discarded,
     * recorded or told.
     *
     * @param name The push.
     * @param ex The refusal.
     * @return The error, with what waits now when anything does.
     */
    static NewerPushWaits newerPushWaits(final String name, final GateException.NewerPushWaits ex) {
        return new NewerPushWaits(name, ex.reviewed(), ex.now());
    }

    /**
     * A review refusal as the contract's error of the same name, with the rule or limit it names;
     * never a producer's text.
     *
     * @param refusal The refusal.
     * @param push The push it is about, or {@code null} when none was found.
     * @return The error.
     */
    static ContractException review(final ReviewRefusal refusal, final @Nullable Push push) {
        final String detail = refusal.detail() == null ? "" : refusal.detail();
        return switch (refusal.error()) {
            case TEXT_REFUSED -> new TextRefused(detail);
            case TOO_LARGE -> new TooLarge(detail);
            // The push as the call found it is the commit the call was checked against, the one
            // reviewed; a refusal carries no commit, so where the push moved is unknown here.
            case MOVED_SINCE_REVIEW ->
                    new MovedSinceReview(
                            push == null ? "" : push.name(), push == null ? "" : push.head(), "");
            case NO_SUCH_PUSH -> new NoSuchPush();
            case ANCHOR_OUTSIDE_BLOB -> new AnchorOutsideBlob();
            case NOT_A_REGULAR_FILE -> new NotARegularFile();
            case FIX_OUTSIDE_ANCHOR -> new FixOutsideAnchor();
            case OLD_SIDE_FIX -> new OldSideFix();
            case NO_SUCH_THREAD -> new NoSuchThread();
            case CURSOR_REFUSED -> new CursorRefused();
            case ID_REUSED -> new IdReused();
        };
    }

    /**
     * A decision on a held item that was not taken.
     *
     * @param ex The refusal.
     * @return The error naming the item.
     */
    static ContractException hold(final HoldRefused ex) {
        return switch (ex.reason()) {
            case NO_SUCH_ITEM -> new NoSuchItem(ex.id());
            case ALREADY_DECIDED -> new AlreadyDecided(ex.id());
            case DIGEST_CHANGED -> new DigestChanged(ex.id());
            case LAPSED -> new Lapsed(ex.id());
        };
    }

    /**
     * A merge of a change from another machine that is not shown, not signed or not pushed.
     *
     * @param refused Why.
     * @return The error with what the person needs next.
     */
    static ContractException merge(final MergeRefused refused) {
        return switch (refused) {
            case MergeRefused.NotTaken ex -> new InvalidParameter(ex.parameter());
            case MergeRefused.Moved ex -> new MovedSinceReview(ex.name(), ex.reviewed(), ex.now());
            case MergeRefused.AlreadyThere ex -> new AlreadyUpstream(ex.name());
            case MergeRefused.Conflict ex -> new MergeConflict(ex.files());
            case MergeRefused.TooLarge ex -> new MergeTooLarge(ex.bytes(), ex.limit());
            case MergeRefused.NotTheProjects ex ->
                    new NotTheProjectsRepository(ex.address(), ex.expected());
            case MergeRefused.NoAuthor ex -> new NoAuthor();
            case MergeRefused.NoCredential ex ->
                    new MergeCredentialMissing(ex.outcome(), ex.detail());
            case MergeRefused.NoKey ex -> new NoSigningKey(ex.detail());
            case MergeRefused.Unreadable ex ->
                    new UpstreamUnreadable(ex.why(), ex.detail(), ex.fix());
            case MergeRefused.BranchMoved ex -> new BranchMoved(ex.branch(), ex.now());
            case MergeRefused.NotSigned ex -> new SigningFailed(ex.detail());
            case MergeRefused.Gone ex -> new PreparationGone();
            case MergeRefused.NotPushed ex -> new MergePushRefused(ex.detail());
        };
    }

    /**
     * A place that could not be read, by the refusal's name and fields.
     *
     * @param name The error's name.
     * @param fields Its fields.
     * @return The error.
     * @throws IllegalStateException For a name no place is refused by.
     */
    static ContractException place(final String name, final Map<String, Object> fields) {
        return switch (name) {
            case "PlaceUnreadable" ->
                    new PlaceUnreadable(text(fields, "reason"), text(fields, "detail"));
            case "UnknownForge" -> new UnknownForge(text(fields, "host"));
            case "NoPullRequest" -> new NoPullRequest(text(fields, "branch"));
            case "NoSuchPullRequest" -> new NoSuchPullRequest(text(fields, "url"));
            case "HeadNotInGate" -> new HeadNotInGate(text(fields, "head"));
            case "NotTheTasksPush" -> new NotTheTasksPush(text(fields, "head"));
            case "Failed" -> new Failed(text(fields, "message"));
            case "InvalidParameter" -> new InvalidParameter(text(fields, "parameter"));
            default -> throw new IllegalStateException("no place is refused as " + name);
        };
    }

    /**
     * The host's pull requests not read, for a reason the reader names.
     *
     * @param ex The refusal.
     * @return The error.
     */
    static HostPullRequestsRefused pullRequests(final HostPullRequestReader.Refused ex) {
        return new HostPullRequestsRefused(ex.reason(), String.valueOf(ex.getMessage()));
    }

    /**
     * The host's pull requests not read, since the project could not be taken.
     *
     * @param ex The refusal.
     * @return The error.
     */
    static HostPullRequestsRefused pullRequests(final ProjectTaking.Refused ex) {
        return new HostPullRequestsRefused(ex.reason(), String.valueOf(ex.getMessage()));
    }

    /**
     * No usable person's token for the host's forge.
     *
     * @param ex The refusal.
     * @return The error with the need, the credential found and what stores one.
     */
    static MissingHostForgeToken missingToken(final HostPullRequestReader.MissingToken ex) {
        return new MissingHostForgeToken(need(ex.need()), ex.credential(), STORE_HOST_TOKEN);
    }

    /**
     * Says a refused gathered push as the contract's error of its kind, with the fields it carries;
     * a field the refusal does not name reads as empty.
     *
     * @param ex The refusal.
     * @return The error.
     * @throws IllegalStateException For a central token refusal that names no need, or a shut
     *     vault's that names no unlock route.
     */
    static ContractException gathered(final HostGatherRefusal ex) {
        final Map<String, Object> details = ex.details();
        final String repository = text(details, "repository");
        final List<String> pushed = texts(details, "pushed");
        final List<String> upToDate = texts(details, "upToDate");
        return switch (ex.kind()) {
            case VAULT_SHUT -> {
                final HostGatherRefusal.Unlock unlock = ex.unlock();
                if (unlock == null) {
                    throw new IllegalStateException("a shut vault's refusal names no unlock route");
                }
                yield new CentralVaultShut(unlock.word(), unlock.command());
            }
            case MISSING_CENTRAL_TOKEN ->
                    new MissingCentralToken(
                            needIn(details),
                            texts(details, "storeCommand"),
                            optional(details, "credential"));
            case CENTRAL_TOKEN_REFUSED ->
                    new CentralTokenRefused(
                            needIn(details),
                            optional(details, "credential"),
                            texts(details, "storeCommand"),
                            repository,
                            pushed,
                            upToDate,
                            optional(details, "forge"),
                            details.get("status") instanceof Number status
                                    ? (Long) status.longValue()
                                    : null);
            case NOTHING_TO_PUSH -> new NothingToPush(pushed, upToDate);
            case HOST_TOKEN ->
                    // Only the busy lock is said as such; any other reason is the issuer's.
                    new HostPushTokenUnavailable(
                            "busy".equals(details.get("reason")) ? "busy" : "issuer",
                            STORE_HOST_TOKEN);
            case PUSH ->
                    new CentralPushRefused(
                            repository, reason(details), text(details, "branch"), pushed, upToDate);
            case CANCELLED -> new CentralPushUncertain(repository, pushed, upToDate);
            case HOST ->
                    new HostPushRefused(reason(details), ex.code(), repository, pushed, upToDate);
        };
    }

    /**
     * A gathered push that failed in a way no refusal names, said without its message, which may
     * hold a child process's secret.
     *
     * @return The error as {@code unexpected}.
     */
    static HostPushRefused gatheredUnexpectedly() {
        return new HostPushRefused("unexpected", 70, "", List.of(), List.of());
    }

    /** A credential's need as the contract states it: its instance, never an address beside it. */
    private static Need need(final CredentialNeed need) {
        return Need.builder()
                .instance(
                        CredentialInstance.builder()
                                .adapter(need.instance().adapter())
                                .address(need.instance().address())
                                .path(need.instance().path())
                                .build())
                .service(need.service())
                .function(need.function())
                .holder(
                        CredentialHolder.builder()
                                .kind(need.holder().kind())
                                .identity(need.holder().identity())
                                .build())
                .account(need.account())
                .kind(need.kind())
                .build();
    }

    /** The need a central refusal states; its absence is a defect. */
    private static Need needIn(final Map<String, Object> details) {
        final CredentialNeed need = NeedMaps.read(details.get("need"));
        if (need == null) {
            throw new IllegalStateException("a central token refusal names no need");
        }
        return need(need);
    }

    private static String reason(final Map<String, Object> details) {
        final String reason = optional(details, "reason");
        return reason == null ? "transfer" : reason;
    }

    private static @Nullable String optional(final Map<String, Object> details, final String name) {
        return details.get(name) instanceof String text ? text : null;
    }

    private static String text(final Map<String, Object> details, final String name) {
        final String text = optional(details, name);
        return text == null ? "" : text;
    }

    private static List<String> texts(final Map<String, Object> details, final String name) {
        final List<String> texts = new ArrayList<>();
        if (details.get(name) instanceof List<?> list) {
            list.forEach(each -> texts.add(String.valueOf(each)));
        }
        return texts;
    }
}
