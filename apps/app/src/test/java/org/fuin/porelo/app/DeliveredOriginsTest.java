package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests for naming which delivery a pushed file came in through. */
class DeliveredOriginsTest {

    private static final String SHA1 = "45b983be36b73c0788dc9cbcb76cbb80fc7bb057";

    private static final String SHA256 =
            "96c18f0297e38d01f4b2dacddea4259aea6b2961eb0822bd2c0c3f6029030045";

    private static HandIns.Delivered handedIn(final String name, final String by) {
        return handedIn(name, by, null);
    }

    private static HandIns.Delivered handedIn(
            final String name, final String by, final @Nullable String from) {
        return new HandIns.Delivered(
                new HandIns.HandedFile(name, 3, "aa", "2026-11-08T09:00:00Z", by, "run", from),
                Map.of("sha1", SHA1, "sha256", SHA256));
    }

    @Test
    void aPushedFileWithAHandedInFilesContentNamesThatHandInAtAnyPath() {
        final Map<String, DeliveredOrigins.Origin> origins =
                DeliveredOrigins.of(
                        List.of(handedIn("h.txt", "alice")),
                        new GitGate.Blobs(
                                "sha1", Map.of("docs/copied.txt", SHA1, "own.txt", "beef")));

        assertThat(origins)
                .as("only the file with the delivered content is named")
                .containsOnlyKeys("docs/copied.txt");
        assertThat(origins.get("docs/copied.txt").asMap())
                .as("the hand-in it came in through")
                .containsEntry("kind", "HAND_IN")
                .containsEntry("name", "h.txt")
                .containsEntry("by", "alice")
                .containsEntry("at", "2026-11-08T09:00:00Z");
    }

    @Test
    void theMirrorsObjectFormatChoosesWhichIdIsCompared() {
        final GitGate.Blobs sha256Mirror = new GitGate.Blobs("sha256", Map.of("h.txt", SHA256));
        final GitGate.Blobs sha1Mirror = new GitGate.Blobs("sha1", Map.of("h.txt", SHA256));

        assertThat(DeliveredOrigins.of(List.of(handedIn("h.txt", "alice")), sha256Mirror))
                .as("a sha256 mirror matches the sha256 id")
                .containsOnlyKeys("h.txt");
        assertThat(DeliveredOrigins.of(List.of(handedIn("h.txt", "alice")), sha1Mirror))
                .as("the other format's id is never taken for this one")
                .isEmpty();
    }

    @Test
    void aTaskGivenNothingNamesNoOrigin() {
        assertThat(DeliveredOrigins.of(List.of(), new GitGate.Blobs("sha1", Map.of("a", SHA1))))
                .as("everything is the agent's own")
                .isEmpty();
    }

    @Test
    void theLatestOfTwoDeliveriesWithTheSameContentIsNamed() {
        final Map<String, DeliveredOrigins.Origin> origins =
                DeliveredOrigins.of(
                        List.of(handedIn("first.txt", "alice"), handedIn("second.txt", "bob")),
                        new GitGate.Blobs("sha1", Map.of("h.txt", SHA1)));

        assertThat(origins.get("h.txt").asMap())
                .as("the one the agent saw last")
                .containsEntry("name", "second.txt");
    }

    @Test
    void aFetchedFilesOriginNamesItsAddressAndNeverHidesAPersonsHandInOfTheSameContent() {
        // Harm: a review shows a stranger's file as the person's, or theirs as a stranger's.
        final String from = "https://files.example/files/7";
        final GitGate.Blobs pushed = new GitGate.Blobs("sha1", Map.of("h.txt", SHA1));
        final HandIns.Delivered fetched = handedIn("fetched.txt", "alice", from);
        final HandIns.Delivered given = handedIn("given.txt", "alice");

        assertThat(DeliveredOrigins.of(List.of(fetched), pushed).get("h.txt").asMap())
                .containsEntry("from", from);
        for (final List<HandIns.Delivered> order :
                List.of(List.of(fetched, given), List.of(given, fetched))) {
            assertThat(DeliveredOrigins.of(order, pushed).get("h.txt").asMap())
                    .containsEntry("name", "given.txt")
                    .doesNotContainKey("from");
        }
    }
}
