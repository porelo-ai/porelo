package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.agent.api.UsageRewrite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Keeps the usage rewrite to what the agent's declaration says, and nothing else. */
class UsageRequestTest {

    private static final UsageDeclaration DECLARED =
            new UsageDeclaration(
                    List.of("/v1/example", ":generate"),
                    List.of(
                            new UsageRewrite(
                                    "/v1/example",
                                    true,
                                    Map.of("options.include_usage", Boolean.TRUE))),
                    List.of());

    private static UsageRequest prepare(String method, String target, byte[] body, String coding) {
        return UsageRequest.prepare(method, target, body, coding, DECLARED);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/other", "/v1/example/count", ":other", "/v1/EXAMPLE"})
    void aPathNoSuffixDeclaresIsNeitherObservedNorRewritten(String path) {
        final byte[] original = bytes("{ \"stream\": true }");

        final var request = prepare("POST", path, original, null);

        assertThat(request.body()).isEqualTo(original);
        assertThat(request.plain()).as("nothing is read").isEmpty();
        assertThat(request.asked()).isFalse();
        assertThat(UsageRequest.matches(DECLARED, path)).isFalse();
    }

    @Test
    void anAgentThatDeclaresNothingObservesNothing() {
        final byte[] original = bytes("{ \"stream\": true }");

        final var request = UsageRequest.prepare("POST", "/v1/example", original, null, null);

        assertThat(request.body()).isEqualTo(original);
        assertThat(UsageRequest.matches(null, "/v1/example")).isFalse();
    }

    @Test
    void aSuffixIsComparedWithThePathNotItsQuery() {
        assertThat(UsageRequest.matches(DECLARED, "/v1/example?a=/other")).isTrue();
        assertThat(UsageRequest.matches(DECLARED, "/m/x:generate?alt=sse")).isTrue();
        assertThat(UsageRequest.matches(DECLARED, "/v1/other?next=/v1/example")).isFalse();
    }

    @Test
    void onlyAPostIsObserved() {
        assertThat(UsageRequest.observes(DECLARED, "POST", "/v1/example")).isTrue();
        assertThat(UsageRequest.observes(DECLARED, "GET", "/v1/example")).isFalse();
    }

    @Test
    void aStreamedRequestGetsTheDeclaredMemberAndOthersSurvive() {
        final var request =
                prepare(
                        "POST",
                        "/v1/example",
                        bytes(
                                "{\"stream\":true,\"options\":{\"include_usage\":false,\"other\":true}}"),
                        null);

        assertThat(request.asked()).isTrue();
        assertThat(request.rewritten()).isTrue();
        assertThat(new String(request.body(), StandardCharsets.UTF_8))
                .contains("\"include_usage\":true", "\"other\":true");
        assertThat(request.plain())
                .as("what the adapter is shown is what goes upstream")
                .isEqualTo(request.body());
    }

    @Test
    void aMissingObjectOnThePathIsCreated() {
        final var request = prepare("POST", "/v1/example", bytes("{\"stream\":true}"), null);

        assertThat(new String(request.body(), StandardCharsets.UTF_8))
                .contains("\"options\":{\"include_usage\":true}");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ \"stream\": false }",
                "{\"other\":1}",
                "not JSON",
                "{\"stream\":true,broken}",
                "[]",
                "{\"stream\":true,\"options\":3}",
            })
    void aBodyTheRuleDoesNotApplyToStaysUntouched(String body) {
        final byte[] original = bytes(body);

        assertThat(prepare("POST", "/v1/example", original, null).body())
                .as(
                        "a failed parse, an unstreamed request or a path through a non-object keeps all bytes")
                .isEqualTo(original);
    }

    @Test
    void aRuleThatDoesNotAskForTheStreamAppliesToEveryBody() {
        final UsageDeclaration always =
                new UsageDeclaration(
                        List.of("/v1/example"),
                        List.of(new UsageRewrite("/v1/example", false, Map.of("flag", 1L))),
                        List.of());

        final var request =
                UsageRequest.prepare("POST", "/v1/example", bytes("{\"a\":1}"), null, always);

        assertThat(new String(request.body(), StandardCharsets.UTF_8)).contains("\"flag\":1");
    }

    @Test
    void aRequestThatHoldsEveryValueAlreadyGoesAsItCame() {
        final byte[] body =
                bytes(
                        "{ \"stream\": true, \"options\": { \"include_usage\": true }, \"seed\": 1.0 }");

        final var request = prepare("POST", "/v1/example", body, null);

        assertThat(request.body()).as("the bytes").isEqualTo(body);
        assertThat(request.rewritten()).isFalse();
        assertThat(request.asked()).as("the broker asked for nothing").isFalse();
        assertThat(request.plain()).as("still read, for the adapter").isEqualTo(body);
    }

    @Test
    void aGetIsNeverRewritten() {
        final byte[] body = bytes("{\"stream\":true}");

        assertThat(prepare("GET", "/v1/example", body, null).body()).isEqualTo(body);
    }

    @Test
    void aCompressedRequestIsSentAsPlainJson() throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var zip = new java.util.zip.GZIPOutputStream(bytes)) {
            zip.write(bytes("{\"stream\":true}"));
        }

        final var request = prepare("POST", "/v1/example", bytes.toByteArray(), "identity, gzip");

        assertThat(request.rewritten())
                .as("the relay must drop Content-Encoding and recalculate length")
                .isTrue();
        assertThat(new String(request.body(), StandardCharsets.UTF_8)).contains("include_usage");
    }

    @Test
    void aCompressedRequestNotRewrittenIsShownDecodedToTheAdapter() throws Exception {
        final DeclaredNone none = new DeclaredNone();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var zip = new java.util.zip.GZIPOutputStream(bytes)) {
            zip.write(bytes("{\"model\":\"m\"}"));
        }

        final var request =
                UsageRequest.prepare(
                        "POST", "/v1/example", bytes.toByteArray(), "gzip", none.declaration);

        assertThat(request.body()).as("sent as it came").isEqualTo(bytes.toByteArray());
        assertThat(new String(request.plain(), StandardCharsets.UTF_8))
                .isEqualTo("{\"model\":\"m\"}");
    }

    /** A declaration of one path and no rewrite. */
    private static final class DeclaredNone {
        final UsageDeclaration declaration =
                new UsageDeclaration(List.of("/v1/example"), List.of(), List.of());
    }

    @Test
    void exactNumbersElsewhereInTheRequestSurviveARewrite() {
        final var changed =
                prepare(
                        "POST",
                        "/v1/example",
                        bytes(
                                "{\"stream\":true,\"seed\":9007199254740993,\"c\":[0.123456789012345678901]}"),
                        null);

        assertThat(new String(changed.body(), StandardCharsets.UTF_8))
                .contains("9007199254740993", "0.123456789012345678901");
    }

    @Test
    void aRequestOverAMebibyteIsStillRewrittenAndOneNotRewrittenIsNotRead() {
        final String padding = "x".repeat(2 * 1024 * 1024);

        final var rewritten =
                prepare(
                        "POST",
                        "/v1/example",
                        bytes("{\"stream\":true,\"m\":\"" + padding + "\"}"),
                        null);
        final var other =
                prepare(
                        "POST",
                        "/m/x:generate",
                        bytes("{\"stream\":true,\"m\":\"" + padding + "\"}"),
                        null);

        assertThat(rewritten.asked()).as("long contexts are asked too").isTrue();
        assertThat(other.plain()).as("over the observation bound: not read").isEmpty();
        assertThat(other.rewritten()).isFalse();
    }
}
