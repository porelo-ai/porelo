package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.gate.CommentIntake;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.CommentCheck;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.Origin;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewComments;
import org.fuin.porelo.gate.review.ReviewCounts;
import org.fuin.porelo.gate.review.ReviewSarif;
import org.fuin.porelo.gate.review.Side;
import org.fuin.porelo.gate.review.Task;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The daemon's Comments answer for a waiting push whose threads hold a signed and an unsigned
 * task's item, made by the real journal and the real SARIF writer, over the daemon's socket.
 */
class GateCommentsUnsignedTest {

    private static final Push SHOP =
            new Push(
                    "uc",
                    "shop",
                    "shop-2",
                    "a".repeat(40),
                    "b".repeat(40),
                    "0123456789ab".repeat(4));

    /** Where the page is kept, for a reader of the profile to take as its fixture. */
    private static final Path FIXTURE = Path.of("target", "fixture-unsigned-comments.sarif.json");

    @TempDir Path dir;

    private @Nullable VarlinkServer server;
    private @Nullable VarlinkClient client;

    @AfterEach
    void close() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @Test
    void theCommentsPageMarksTheUnsignedTasksItemAndNotTheSignedOnes() throws Exception {
        final ReviewComments store = new ReviewComments(dir.resolve("review"));
        store.keep(SHOP, comment("src/Shop.java", "Signed."), Origin.of(new Task("shop-2")), null);
        store.keep(
                SHOP,
                comment("src/Cart.java", "Unsigned."),
                Origin.unsigned(new Task("shop-3")),
                null);
        final CommentCheck check = (push, item) -> java.util.Optional.empty();
        final CommentIntake.Parts parts =
                new CommentIntake.Parts(
                        (project, repository, name) -> SHOP,
                        check,
                        store,
                        new ReviewSarif(),
                        push -> new ReviewCounts.Counts(0, 0, List.of()),
                        (container, push, item) -> false);
        final VarlinkServer serving =
                new VarlinkServer(dir.resolve("c.sock"), PoreloDaemon.INTERFACE);
        server = serving;
        GateMethods.registerComments(serving, parts);
        Thread.ofVirtual().start(serving);
        final VarlinkClient calling = new VarlinkClient(serving.socketPath());
        client = calling;

        final Map<String, Object> answer =
                calling.call(
                        PoreloDaemon.INTERFACE + ".Comments",
                        Map.of("project", "uc", "repository", "shop", "name", "shop-2"));

        final String sarif = (String) answer.get("sarif");
        Files.createDirectories(FIXTURE.getParent());
        Files.writeString(FIXTURE, sarif, StandardCharsets.UTF_8);
        final List<?> runs = (List<?>) map(Json.parseExact(sarif)).get("runs");
        final List<?> results = (List<?>) map(runs.get(0)).get("results");
        assertThat(results).hasSize(2);
        assertThat(map(map(results.get(0)).get("properties")))
                .containsEntry("porelo/sourceKind", "task")
                .containsEntry("porelo/taskId", "shop-2")
                .doesNotContainKey("porelo/unsigned");
        assertThat(map(map(results.get(1)).get("properties")))
                .containsEntry("porelo/sourceKind", "task")
                .containsEntry("porelo/taskId", "shop-3")
                .containsEntry("porelo/unsigned", true);
        assertThat(map(map(runs.get(0)).get("properties")))
                .containsEntry("porelo/completeness", "complete");
    }

    private static ReviewComment comment(final String path, final String text) {
        return new ReviewComment(new LineAnchor(path, Side.NEW, 3, 5), new Body(text), null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) Objects.requireNonNull(value);
    }
}
