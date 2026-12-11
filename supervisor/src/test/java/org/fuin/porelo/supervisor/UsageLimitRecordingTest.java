package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.core.UsageLimits;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The broker records a limit an answer says is reached and clears it on a positive answer. */
class UsageLimitRecordingTest {

    @TempDir Path dir;

    private static AnswerUsage answer(
            String model, boolean complete, boolean error, @Nullable Boolean reached) {
        return new AnswerUsage(
                "test-format",
                model,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                null,
                complete,
                error,
                reached,
                null);
    }

    private VaultProxy.Usage usage() {
        return new VaultProxy.Usage(
                dir.resolve("usage.jsonl"),
                "test-agent",
                "test-provider",
                "test-key",
                null,
                null,
                dir.resolve("usage-limits"));
    }

    private void observe(int status, AnswerUsage read) {
        final UsageReading reading =
                new UsageReading(
                        "test-agent",
                        "/v1/example",
                        "{}".getBytes(StandardCharsets.UTF_8),
                        false,
                        (target, request, stream, events, code, headers) -> read,
                        List.of(),
                        line -> {});
        reading.start(false, status);
        final byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        reading.accept(body, body.length);
        reading.finish(null);
        UsageObservation.limits(usage(), "test-provider", "test-key", reading);
    }

    private List<UsageLimits.Limit> standing() {
        return new UsageLimits(dir.resolve("usage-limits"))
                .standing(Instant.now(), line -> {})
                .orElseThrow();
    }

    @Test
    void aLimitIsRecordedUnderTheCredentialAndClearedByAPositiveAnswerOfTheSameModel() {
        observe(429, answer("model", true, true, Boolean.TRUE));
        assertThat(standing())
                .singleElement()
                .extracting(UsageLimits.Limit::credential)
                .isEqualTo("test-key");

        observe(500, answer("model", true, true, null));
        observe(200, answer("model", false, false, null));
        observe(200, answer("another-model", true, false, null));
        assertThat(standing())
                .as("a failed answer, an aborted one and another model's leave the limit")
                .hasSize(1);

        observe(200, answer("model", true, false, null));
        assertThat(standing()).isEmpty();
    }
}
