package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A pull request on this machine's loopback forge, at plain http on {@code 127.0.0.1} with a port:
 * its reference, its facts and a scanner's target take it, and every other plain http address is
 * refused as one that is not https.
 */
class LoopbackPullRequestTest {

    private static final String SHA = "a".repeat(40);

    private static final String PR = "http://127.0.0.1:3000/shop/app/pulls/1";

    /** Every plain http address but the one exception; each fails for its own reason. */
    private static final List<String> REFUSED =
            List.of(
                    "http://127.0.0.1/shop/app/pulls/1",
                    "http://127.0.0.1:0/shop/app/pulls/1",
                    "http://127.0.0.1:03000/shop/app/pulls/1",
                    "http://127.0.0.1:65536/shop/app/pulls/1",
                    "http://localhost:3000/shop/app/pulls/1",
                    "http://[::1]:3000/shop/app/pulls/1",
                    "http://forge.example:3000/shop/app/pulls/1",
                    "http://forge.example/shop/app/pulls/1");

    @Test
    void aLoopbackPullRequestIsReferencedAtItsHost() {
        final PullRequestRef ref = PullRequestRef.of(URI.create(PR));
        assertThat(ref.forge()).as("the forge is the address's host").isEqualTo("127.0.0.1");
        assertThat(ref.url()).as("the address as given").isEqualTo(URI.create(PR));
    }

    @Test
    void anyOtherPlainHttpPullRequestIsRefusedAsNotHttps() {
        for (final String url : REFUSED) {
            assertThatThrownBy(() -> PullRequestRef.of(URI.create(url)))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("https");
        }
    }

    @Test
    void aLoopbackPullRequestWithAUserQueryOrFragmentIsRefused() {
        for (final String url :
                List.of(
                        "http://user@127.0.0.1:3000/shop/app/pulls/1",
                        "http://127.0.0.1:3000@forge.example/shop/app/pulls/1",
                        "http://127.0.0.1:3000/shop/app/pulls/1?x=1",
                        "http://127.0.0.1:3000/shop/app/pulls/1#x")) {
            assertThatThrownBy(() -> PullRequestRef.of(URI.create(url)))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theFactsOfALoopbackPullRequestNameItsRepositoryThere() {
        final PullRequestRef ref = PullRequestRef.of(URI.create(PR));
        assertThat(facts(ref, "http://127.0.0.1:3000/shop/app").repository())
                .as("the repository at the loopback forge")
                .isEqualTo("http://127.0.0.1:3000/shop/app");
        for (final String repository :
                List.of(
                        "http://127.0.0.1/shop/app",
                        "http://127.0.0.1:03000/shop/app",
                        "http://localhost:3000/shop/app",
                        "http://forge.example/shop/app")) {
            assertThatThrownBy(() -> facts(ref, repository))
                    .as(repository)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("https");
        }
    }

    @Test
    void aScannerTargetsTheLoopbackRepositoryAndNoOtherPlainHttpOne() {
        assertThat(target("http://127.0.0.1:3000/shop/app").repository())
                .as("the repository at the loopback forge")
                .isEqualTo("http://127.0.0.1:3000/shop/app");
        for (final String repository :
                List.of(
                        "http://127.0.0.1/shop/app",
                        "http://localhost:3000/shop/app",
                        "http://forge.example:3000/shop/app")) {
            assertThatThrownBy(() -> target(repository))
                    .as(repository)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static PullRequestFacts facts(final PullRequestRef ref, final String repository) {
        return new PullRequestFacts(
                ref,
                repository,
                SHA,
                SHA,
                SHA,
                PullRequestState.OPEN,
                false,
                null,
                null,
                null,
                null);
    }

    private static ScannerTarget target(final String repository) {
        return new ScannerTarget(
                new Scanner("scanner-test"),
                UUID.randomUUID().toString(),
                repository,
                SHA,
                Path.of("/verified/repository"));
    }
}
