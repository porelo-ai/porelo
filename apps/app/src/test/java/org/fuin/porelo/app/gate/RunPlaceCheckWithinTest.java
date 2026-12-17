package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.junit.jupiter.api.Test;

/**
 * A pull request lies within a repository when its origin, default ports normalized, is the same.
 */
class RunPlaceCheckWithinTest {

    private static PullRequestRef ref(final String url) {
        return PullRequestRef.of(URI.create(url));
    }

    @Test
    void aDefaultPortAndNoPortAreOneOriginInEitherDirection() {
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example:443/uc/app.git",
                                ref("https://forge.example/uc/app/pull/1")))
                .as("the upstream names the default port")
                .isTrue();
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example/uc/app.git",
                                ref("https://forge.example:443/uc/app/pull/1")))
                .as("the pull request names it")
                .isTrue();
    }

    @Test
    void anotherPortIsAnotherOrigin() {
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example:8443/uc/app.git",
                                ref("https://forge.example/uc/app/pull/1")))
                .as("a port that is not the default")
                .isFalse();
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example:8443/uc/app.git",
                                ref("https://forge.example:8443/uc/app/pull/1")))
                .as("the same port")
                .isTrue();
    }

    @Test
    void anSshUpstreamTakesNoPortOfTheWebAddress() {
        assertThat(
                        RunPlaceCheck.within(
                                "ssh://git@forge.example:22/uc/app.git",
                                ref("https://forge.example/uc/app/pull/1")))
                .as("ssh's default port is no web port")
                .isTrue();
        assertThat(
                        RunPlaceCheck.within(
                                "git@forge.example:uc/app.git",
                                ref("https://forge.example/uc/app/pull/1")))
                .as("the scp form")
                .isTrue();
    }

    @Test
    void aLoopbackPullRequestIsWithinTheUpstreamOfItsOwnSchemeAndPortAlone() {
        assertThat(
                        RunPlaceCheck.within(
                                "http://127.0.0.1:3000/uc/app.git",
                                ref("http://127.0.0.1:3000/uc/app/pulls/1")))
                .as("the same origin")
                .isTrue();
        assertThat(
                        RunPlaceCheck.within(
                                "http://127.0.0.1:3000/uc/app.git",
                                ref("http://127.0.0.1:9999/uc/app/pulls/1")))
                .as("another port")
                .isFalse();
        assertThat(
                        RunPlaceCheck.within(
                                "http://127.0.0.1:3000/uc/app.git",
                                ref("https://127.0.0.1:3000/uc/app/pulls/1")))
                .as(
                        "an https pull request under an http upstream: no loopback pair, its old answer")
                .isTrue();
        assertThat(
                        RunPlaceCheck.within(
                                "https://127.0.0.1:3000/uc/app.git",
                                ref("http://127.0.0.1:3000/uc/app/pulls/1")))
                .as("an http pull request under an https upstream")
                .isFalse();
        assertThat(
                        RunPlaceCheck.within(
                                "git@127.0.0.1:uc/app.git",
                                ref("http://127.0.0.1:3000/uc/app/pulls/1")))
                .as("an http pull request under an ssh upstream, which names no web port")
                .isFalse();
    }

    @Test
    void aPlainHttpUpstreamKeepsItsOldAnswerForAnHttpsPullRequest() {
        assertThat(
                        RunPlaceCheck.within(
                                "http://forge.example:8080/uc/app.git",
                                ref("https://forge.example/uc/app/pull/1")))
                .as("the port of a plain http upstream was never compared outside the loopback")
                .isTrue();
    }

    @Test
    void aMalformedUpstreamIsNotWithinAndThrowsNothing() {
        for (final String upstream :
                List.of(
                        "https://forge.example:99x/uc/app.git",
                        "https://forge.example/uc/a pp.git",
                        "http://127.0.0.1:3000/uc/a pp.git")) {
            assertThat(RunPlaceCheck.within(upstream, ref("http://127.0.0.1:3000/uc/app/pulls/1")))
                    .as(upstream)
                    .isFalse();
            assertThat(RunPlaceCheck.within(upstream, ref("https://forge.example/uc/app/pull/1")))
                    .as(upstream)
                    .isFalse();
        }
    }

    @Test
    void aSiblingRepositoryIsNotWithin() {
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example/uc/app.git",
                                ref("https://forge.example/uc/secret/pulls/3")))
                .as("another repository of the same owner")
                .isFalse();
    }
}
