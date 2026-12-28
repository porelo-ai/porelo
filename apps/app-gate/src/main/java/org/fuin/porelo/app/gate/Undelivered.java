package org.fuin.porelo.app.gate;

import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.jspecify.annotations.Nullable;

/** Why a released item did not arrive at its place, in words for the person who released it. */
final class Undelivered {

    /** What an adapter answers for a comment whose lines are more than its forge takes. */
    private static final String TOO_MANY_LINES =
            ForgeWrite.NOT_IN_PROFILE + ": runs[0].results[0].region";

    private Undelivered() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says why an item did not arrive.
     *
     * @param held The item.
     * @return The words on one line, escaped, or {@code null} for one that is not known to have
     *     failed.
     */
    static @Nullable String said(final Held held) {
        if (held.state() == HeldState.OUTCOME_UNKNOWN) {
            return "it may have gone out, and nothing says whether it did: look at "
                    + TerminalText.line(held.place())
                    + ", then take it off with refuse";
        }
        final String reason = held.reason();
        if (held.state() != HeldState.NOT_DELIVERED || reason == null) {
            return null;
        }
        if (TOO_MANY_LINES.equals(reason)) {
            return "it did not go out. The comment spans more lines than the forge takes. Refuse"
                    + " it; the agent can write it again on fewer lines.";
        }
        final int detail = reason.indexOf(": ");
        final String words = words(detail < 0 ? reason : reason.substring(0, detail));
        return "it did not go out: "
                + (words.isEmpty()
                        ? TerminalText.line(reason)
                        : words + " (" + TerminalText.line(reason) + ")");
    }

    /** A rule's words; empty for one that says it itself. */
    private static String words(final String reason) {
        return switch (reason) {
            case "NotInProfile" -> "the forge does not take a comment like this one";
            case "MovedSinceReview" -> "the pull request has other commits since it was written";
            case "NoSuchThread" -> "the thread it belongs to is not there";
            case "NoSuchPullRequest" -> "the pull request is not there";
            case "CredentialRefused" -> "the forge refused the token, or it lacks the right";
            case "MissingForgeToken" -> "no token for the forge could be used";
            case "RateLimited" -> "the forge takes no more for now";
            case "NotSent" -> "nothing was sent";
            case "Unreachable" -> "the forge could not be reached";
            case ReleasedSender.PLACE_UNREACHABLE -> "its pull request can no longer be found";
            default -> "";
        };
    }
}
