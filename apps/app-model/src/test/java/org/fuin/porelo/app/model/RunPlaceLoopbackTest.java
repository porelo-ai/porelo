package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A reviewer's run at a pull request on this machine's loopback forge, at plain http on {@code
 * 127.0.0.1} with a port, is placed and pinned there and read back; any other plain http repository
 * is refused as one that is not https.
 */
class RunPlaceLoopbackTest {

    private static final String HEAD = "a".repeat(40);

    private static final String BASE = "b".repeat(40);

    private static final String REPOSITORY = "http://127.0.0.1:3000/acme/shop";

    @TempDir Path state;

    @Test
    void aRunAtALoopbackPullRequestIsPinnedThereAndReadsBack() throws IOException {
        final RunPlace pinned =
                RunPlace.atPullRequest(parts(), "shop-1", REPOSITORY + "/pulls/7")
                        .pinnedTo(new RunPlace.Pin(HEAD, BASE, REPOSITORY));
        pinned.writeTo(state);
        assertThat(RunPlace.readFrom(state)).as("the record read back").isEqualTo(pinned);
    }

    @Test
    void aPinAtAnyOtherPlainHttpRepositoryIsRefusedAsNotHttps() {
        for (final String repository :
                List.of(
                        "http://127.0.0.1/acme/shop",
                        "http://127.0.0.1:03000/acme/shop",
                        "http://127.0.0.1:65536/acme/shop",
                        "http://localhost:3000/acme/shop",
                        "http://[::1]:3000/acme/shop",
                        "http://forge.example:3000/acme/shop",
                        "http://user@127.0.0.1:3000/acme/shop")) {
            assertThatThrownBy(() -> new RunPlace.Pin(HEAD, BASE, repository))
                    .as(repository)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("https");
        }
    }

    @Test
    void aRunAtAnyOtherPlainHttpPullRequestIsRefused() {
        for (final String url :
                List.of(
                        "http://localhost:3000/acme/shop/pulls/7",
                        "http://127.0.0.1/acme/shop/pulls/7",
                        "http://forge.example:3000/acme/shop/pulls/7")) {
            assertThatThrownBy(() -> RunPlace.atPullRequest(parts(), "shop-1", url))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static TaskParts parts() {
        return TaskParts.anothersWork(List.of(Right.REPLY, Right.OPEN_THREADS));
    }
}
