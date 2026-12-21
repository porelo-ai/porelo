package org.fuin.porelo.app.model;

import java.net.URI;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;

/**
 * Opens reviews on the host's Forgejo with the authoring task's identity, through the forge's
 * adapter.
 */
public final class HostPullRequests implements GitGate.PullRequests {

    private final URI repository;
    private final HostReviews reviews;
    private final Function<String, Optional<String>> tokens;

    /** Public for the tests that use it, which live in another package. */
    public HostPullRequests(
            String upstream,
            Function<String, Optional<String>> tokens,
            Supplier<HostReview> adapters) {
        final URI address = URI.create(upstream);
        final String path = address.getPath();
        if (!path.matches("/[A-Za-z0-9_][A-Za-z0-9._-]*/[A-Za-z0-9_][A-Za-z0-9._-]*\\.git")) {
            throw new GateException("the host's upstream must name <owner>/<repo>.git");
        }
        final int port = address.getPort();
        repository = HostReviews.address(port, path.substring(1, path.length() - 4));
        reviews = new HostReviews(adapters, port);
        this.tokens = tokens;
    }

    @Override
    public String open(String task, String branch, String subject) {
        final String token = tokens.apply(task).orElse("");
        if (token.isBlank() || !token.matches("[\\x21-\\x7e]+")) {
            throw failed(
                    branch,
                    "no usable forge token is kept for this task; unlock the vault and retry");
        }
        try {
            return reviews.open(
                    repository,
                    token,
                    branch,
                    subject,
                    "Reviewed work from Porelo task " + task + ".");
        } catch (HostReviews.Refusal ex) {
            throw failed(branch, String.valueOf(ex.getMessage()), ex.exitCode());
        }
    }

    private static GateException failed(String branch, String why) {
        return failed(branch, why, 70);
    }

    private static GateException failed(String branch, String why, int exitCode) {
        return new GateException(
                "pushed to "
                        + branch
                        + ", but the pull request failed: "
                        + why
                        + "; the approval remains pending; retry gate approve") {
            private static final long serialVersionUID = 1L;

            @Override
            public int exitCode() {
                return exitCode;
            }
        };
    }
}
