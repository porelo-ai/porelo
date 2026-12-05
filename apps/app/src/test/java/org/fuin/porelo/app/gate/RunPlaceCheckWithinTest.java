package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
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
    void aSiblingRepositoryIsNotWithin() {
        assertThat(
                        RunPlaceCheck.within(
                                "https://forge.example/uc/app.git",
                                ref("https://forge.example/uc/secret/pulls/3")))
                .as("another repository of the same owner")
                .isFalse();
    }
}
