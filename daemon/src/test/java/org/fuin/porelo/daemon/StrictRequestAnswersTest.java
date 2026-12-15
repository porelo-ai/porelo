package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the person's socket answers the calls whose strict reading changed an answer a client may
 * rely on, beside the contract-wide cases of {@link StrictRequestsTest}: a field whose absence
 * means "all" is still refused when it is of another type, a well-typed empty value keeps its
 * meaning, an enum read in any case keeps that, a method that refuses unknown fields refuses them
 * and one that does not accepts them.
 *
 * <p>Harm: a malformed call that reads as "everything" clears or pushes everything; a well-formed
 * call a client sends today is refused after the change.
 */
class StrictRequestAnswersTest {

    private static final String INVALID = TypedMethods.INVALID_PARAMETER;

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aFieldWhoseAbsenceMeansAllIsRefusedWhenOfAnotherTypeAndNothingActs() throws Exception {
        assertThat(answer("Clear", Map.of("project", 5L))).isEqualTo(invalid("project"));
        assertThat(answer("Clear", Map.of("project", List.of("uc")))).isEqualTo(invalid("project"));
        assertThat(answer("VaultClear", Map.of("vault", 5L))).isEqualTo(invalid("vault"));
        assertThat(answer("PushToCentral", Map.of("project", "uc", "repositories", "uc")))
                .as("once refused as a selection of the gather, now as the field")
                .isEqualTo(invalid("repositories"));
        assertThat(answer("PushToCentral", Map.of("project", "uc", "repositories", List.of(5L))))
                .isEqualTo(invalid("repositories"));
    }

    @Test
    void aWellTypedEmptyValueKeepsItsMeaning() throws Exception {
        // "" is the whole account, as no project is: a dry run says so and removes nothing.
        assertThat(answer("Clear", Map.of("project", "", "dryRun", true)))
                .isEqualTo(answer("Clear", Map.of("dryRun", true)))
                .doesNotStartWith(INVALID);
    }

    @Test
    void aWholeNumberSentAsAFractionIsRefused() throws Exception {
        assertThat(answer("Start", Map.of("tokenHours", 1.5, "dryRun", true)))
                .isEqualTo(invalid("tokenHours"));
        assertThat(
                        answer(
                                "KeyStock",
                                Map.of(
                                        "project",
                                        "uc",
                                        "purpose",
                                        "marker",
                                        "count",
                                        2.5,
                                        "until",
                                        "2026-01-01T00:00:00Z")))
                .isEqualTo(invalid("count"));
    }

    @Test
    void anEnumReadInAnyCaseKeepsThatAndAnyOtherValueIsRefused() throws Exception {
        final Map<String, @Nullable Object> declared = new HashMap<>();
        declared.put("id", "marker");
        declared.put("instance", Map.of("adapter", "marker", "address", "https://example.org/"));
        declared.put("holder", Map.of("kind", "PERSON"));
        declared.put("kind", "token");
        declared.put("dryRun", true);

        declared.put("source", 5L);
        assertThat(answer("CredentialDeclare", declared)).isEqualTo(invalid("source"));
        declared.put("source", "nowhere");
        assertThat(answer("CredentialDeclare", declared))
                .as("a well-typed source no credential has keeps its own refusal")
                .contains("source is VAULT, FILE, ENVIRONMENT or AGENT");
        declared.put("source", "environment");
        assertThat(answer("CredentialDeclare", declared))
                .as("read in any case, as before: past the source, to its location")
                .doesNotStartWith(INVALID)
                .doesNotContain("source is VAULT, FILE, ENVIRONMENT or AGENT");
    }

    @Test
    void aMethodThatRefusesUnknownFieldsRefusesThemAndAnotherAcceptsThem() throws Exception {
        assertThat(answer("Done", Map.of("task", "porelo-marker-marker", "extra", 1L)))
                .isEqualTo(invalid("extra"));
        assertThat(answer("Tighten", Map.of("dryRun", true, "extra", 1L)))
                .isEqualTo(answer("Tighten", Map.of("dryRun", true)))
                .doesNotStartWith(INVALID);
    }

    private static String invalid(final String field) {
        return INVALID + " " + Map.of("parameter", field) + "; ran []";
    }

    /** A call's answer over a fresh daemon, and the commands it ran. */
    private String answer(final String method, final Map<String, @Nullable Object> call)
            throws Exception {
        final Path home = Files.createTempDirectory(dir, "m");
        final int before = runner.invocations().size();
        final String answer;
        try (VarlinkServer server =
                PoreloDaemon.serving(context(home), home.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                answer = answered(client, method, call);
            }
        }
        final List<String> ran =
                runner.invocations().stream()
                        .skip(before)
                        .map(command -> String.join(" ", command.arguments()))
                        .toList();
        return answer + "; ran " + (answer.startsWith(INVALID) ? ran : List.of());
    }

    private static String answered(
            final VarlinkClient client,
            final String method,
            final Map<String, @Nullable Object> call) {
        try {
            return "answered "
                    + client.call(
                                    PoreloDaemon.INTERFACE + "." + method,
                                    call,
                                    Duration.ofSeconds(5))
                            .keySet();
        } catch (final VarlinkException refused) {
            return refused.getErrorName() + " " + refused.getParameters();
        } catch (final Exception failed) {
            return "failed " + failed;
        }
    }

    private PoreloContext context(final Path home) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> home.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> home.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> home.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> home.resolve("run").toString();
                                    default -> null;
                                },
                        home);
        return new PoreloContext(runner, new PoreloPaths(xdg, home.resolve("bin")), args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
