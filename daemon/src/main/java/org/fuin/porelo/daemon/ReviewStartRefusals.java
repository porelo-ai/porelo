package org.fuin.porelo.daemon;

import java.util.List;
import java.util.stream.Collectors;
import org.fuin.porelo.app.task.StartRefusal;
import org.fuin.porelo.app.task.StartResult;
import org.fuin.porelo.contracts.daemon.common.StartsHold;
import org.fuin.porelo.contracts.daemon.common.UnknownHostKey;
import org.fuin.porelo.contracts.daemon.common.UpstreamUnreadable;
import org.fuin.porelo.contracts.daemon.taskcontrol.BranchTaken;
import org.fuin.porelo.contracts.daemon.taskcontrol.ContainerNameTaken;
import org.fuin.porelo.contracts.daemon.taskcontrol.EarlierWorkWaits;
import org.fuin.porelo.contracts.daemon.taskcontrol.NoCertifiedKey;
import org.fuin.porelo.contracts.daemon.taskcontrol.NotReleased;
import org.fuin.porelo.contracts.daemon.taskcontrol.RightsChanged;
import org.fuin.porelo.contracts.daemon.taskcontrol.SignInNeeded;
import org.fuin.porelo.contracts.daemon.taskcontrol.SourcesRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRuleBroken;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartsHeld;
import org.fuin.porelo.contracts.http.ContractException;
import org.jspecify.annotations.Nullable;

/**
 * Says what {@code Start} answers as an error of its own in the words and the code of a final
 * answer, which is how {@code StartReview} tells all a start refuses beside its own errors.
 */
final class ReviewStartRefusals {

    private ReviewStartRefusals() {}

    /**
     * Returns the refusal a start's error stands for.
     *
     * @param error The error.
     * @return It, or {@code null} for an error {@code StartReview} answers by the same name, such
     *     as {@code VaultLocked}, and for a call that failed.
     */
    static StartResult.@Nullable Refused of(final ContractException error) {
        return switch (error) {
            case StartsHeld held ->
                    refused(
                            StartRefusal.STARTS_HELD,
                            "starts are held back on this machine ("
                                    + held.holds().stream()
                                            .map(StartsHold::kind)
                                            .collect(Collectors.joining(", "))
                                    + "), until you let them go on");
            case SignInNeeded needed ->
                    refused(
                            StartRefusal.SIGN_IN_NEEDED,
                            needed.agent() + " needs a sign-in before it can review");
            case ContainerNameTaken taken ->
                    refused(
                            StartRefusal.NAME_TAKEN,
                            "the name "
                                    + taken.container()
                                    + " is taken already"
                                    + (taken.ownerTask() == null
                                            ? ""
                                            : " by the task " + taken.ownerTask()));
            case RightsChanged _ ->
                    refused(
                            StartRefusal.RIGHTS_CHANGED,
                            "the task was made with other rights or at another place, and keeps"
                                    + " them");
            case StartRuleBroken broken ->
                    refused(
                            StartRefusal.PARTS_BROKEN,
                            broken.rule() + " (" + broken.detail() + ")");
            case BranchTaken taken -> refused(StartRefusal.BRANCH_TAKEN, taken.detail());
            case EarlierWorkWaits waits ->
                    refused(
                            StartRefusal.EARLIER_WORK,
                            "work of an earlier task named "
                                    + waits.task()
                                    + " still waits: "
                                    + waits.subject()
                                    + "; decide it first");
            case SourcesRefused _ ->
                    refused(
                            StartRefusal.SOURCES_REFUSED,
                            "a repository the checkout is made of cannot take part");
            case UpstreamUnreadable unread ->
                    refused(
                            StartRefusal.UPSTREAM_UNREADABLE,
                            unread.detail() + (unread.fix().isEmpty() ? "" : "; " + unread.fix()));
            case UnknownHostKey unmet -> refused(StartRefusal.HOST_NEVER_MET, unmet.detail());
            case NoCertifiedKey none ->
                    refused(
                            StartRefusal.NO_CERTIFIED_KEY,
                            "the project " + none.project() + " has no certified key left");
            case NotReleased none ->
                    refused(
                            StartRefusal.NOT_RELEASED,
                            "no certified key of the project "
                                    + none.project()
                                    + " is released for this repository");
            default -> null;
        };
    }

    private static StartResult.Refused refused(final StartRefusal reason, final String said) {
        return new StartResult.Refused(reason, List.of(said), true);
    }
}
