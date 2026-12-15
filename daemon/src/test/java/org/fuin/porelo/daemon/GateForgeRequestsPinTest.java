package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Pins what PushToCentral, PullRequests, PullRequestsPage and WatchPullRequests answer on the wire:
 * to a call of wrong-typed or missing fields over the daemon's socket, and each refusal of a
 * gathered push with its fields, streamed and not.
 *
 * <p>How a call is read and a refusal said may change behind these methods; what a client sees must
 * not. Every call here is refused before anything is read from the machine.
 */
class GateForgeRequestsPinTest {

    private static final String INVALID = "org.varlink.service.InvalidParameter";

    private static final Map<String, Object> NEED =
            Map.of(
                    "instance",
                    Map.of("adapter", "git", "address", "https://central.example/"),
                    "service",
                    "git",
                    "function",
                    "push",
                    "holder",
                    Map.of("kind", "PERSON"));

    @TempDir Path dir;

    // Harm: a malformed selection pushes something else than was asked, or says another reason.
    @Test
    void pushToCentralRefusesAMalformedFieldByNameAndAnUnusableSelectionAsTheHostsRefusal()
            throws Exception {
        serving(
                client -> {
                    final Outcome selection =
                            outcome(client, "PushToCentral", Map.of("project", "Not A Name"));
                    assertThat(selection.error())
                            .isEqualTo(PoreloDaemon.INTERFACE + ".HostPushRefused");
                    assertThat(selection.fields())
                            .containsOnlyKeys("reason", "code", "repository", "pushed", "upToDate")
                            .containsEntry("reason", "selection")
                            .containsEntry("repository", "")
                            .containsEntry("pushed", List.of())
                            .containsEntry("upToDate", List.of());
                    assertThat(((Number) selection.fields().get("code")).intValue()).isEqualTo(64);
                    // Well-typed, so the host's gather judges them.
                    for (final Map<String, Object> call :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "uc", "repositories", List.of("-x")),
                                    Map.of(
                                            "project",
                                            "uc",
                                            "repositories",
                                            List.of("backend", "backend")))) {
                        assertThat(outcome(client, "PushToCentral", call))
                                .as("PushToCentral " + call)
                                .isEqualTo(selection);
                    }
                    // Malformed: refused naming the field, before the gather is asked.
                    final Map<Map<String, Object>, String> malformed = new LinkedHashMap<>();
                    malformed.put(Map.of(), "project");
                    malformed.put(Map.of("project", 5), "project");
                    malformed.put(Map.of("project", 5, "repositories", List.of(5)), "project");
                    malformed.put(
                            Map.of("project", "uc", "repositories", "backend"), "repositories");
                    malformed.put(
                            Map.of("project", "uc", "repositories", List.of(5)), "repositories");
                    malformed.put(
                            Map.of("project", "uc", "repositories", List.of("backend", 5)),
                            "repositories");
                    malformed.put(
                            Map.of("project", "uc", "repositories", Map.of("a", "b")),
                            "repositories");
                    malformed.forEach(
                            (call, field) ->
                                    assertThat(outcome(client, "PushToCentral", call))
                                            .as("PushToCentral " + call)
                                            .isEqualTo(
                                                    new Outcome(
                                                            INVALID, Map.of("parameter", field))));
                });
    }

    // Harm: a wrong-typed project reads another project's reviews, or a page of a malformed call.
    @Test
    void pullRequestMethodsRefuseAMalformedProjectAndAPageAMalformedPosition() throws Exception {
        serving(
                client -> {
                    for (final String method : List.of("PullRequests", "WatchPullRequests")) {
                        final Outcome none = outcome(client, method, Map.of("project", ""));
                        assertThat(none.error()).as(method + " without a project").isNotNull();
                        assertThat(none.error()).isNotEqualTo(INVALID);
                        assertThat(outcome(client, method, Map.of()))
                                .as(method + " with the project absent")
                                .isEqualTo(new Outcome(INVALID, Map.of("parameter", "project")));
                        assertThat(outcome(client, method, Map.of("project", 5)))
                                .as(method + " with a project of another type")
                                .isEqualTo(new Outcome(INVALID, Map.of("parameter", "project")));
                    }
                    final String reading = "0".repeat(32);
                    assertThat(
                                    outcome(
                                            client,
                                            "PullRequestsPage",
                                            Map.of("project", "uc", "reading", reading, "from", 1)))
                            .isEqualTo(
                                    new Outcome(
                                            PoreloDaemon.INTERFACE + ".PullRequestsReadingGone",
                                            Map.of("project", "uc", "reading", reading)));
                    assertThat(
                                    outcome(
                                            client,
                                            "PullRequestsPage",
                                            Map.of("project", 5, "reading", 5, "from", 0)))
                            .as("a project of another type is refused first")
                            .isEqualTo(new Outcome(INVALID, Map.of("parameter", "project")));
                    assertThat(
                                    outcome(
                                            client,
                                            "PullRequestsPage",
                                            Map.of("project", "uc", "reading", 5, "from", 0)))
                            .isEqualTo(new Outcome(INVALID, Map.of("parameter", "reading")));
                    for (final Map<String, Object> call :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "uc", "reading", reading),
                                    Map.of("project", "uc", "reading", reading, "from", "1"),
                                    Map.of("project", "uc", "reading", reading, "from", 1.5),
                                    Map.of("project", "uc", "reading", reading, "from", true))) {
                        assertThat(outcome(client, "PullRequestsPage", call))
                                .as("PullRequestsPage " + call)
                                .isEqualTo(new Outcome(INVALID, Map.of("parameter", "from")));
                    }
                });
    }

    /** Each refusal of a gathered push, and what the contract's error carries for it. */
    static Stream<Arguments> refusals() {
        final List<String> store = List.of("porelo", "credentials", "store");
        final List<String> hostStore = List.of("porelo", "host", "forge-token", "--if-forge");
        return Stream.of(
                Arguments.of(
                        "the vault does not exist",
                        shut("init", List.of("porelo", "vault", "init")),
                        "CentralVaultShut",
                        Map.of(
                                "unlock",
                                "init",
                                "unlockCommand",
                                List.of("porelo", "vault", "init"))),
                Arguments.of(
                        "a vault opened by passphrase",
                        shut("passphrase", List.of("porelo", "vault", "unlock")),
                        "CentralVaultShut",
                        Map.of(
                                "unlock",
                                "passphrase",
                                "unlockCommand",
                                List.of("porelo", "vault", "unlock"))),
                Arguments.of(
                        "a host vault",
                        shut("host", List.of("porelo", "host", "unlock", "<host>")),
                        "CentralVaultShut",
                        Map.of(
                                "unlock",
                                "host",
                                "unlockCommand",
                                List.of("porelo", "host", "unlock", "<host>"))),
                Arguments.of(
                        "a vault opened by an enrolled device",
                        shut("device", List.of()),
                        "CentralVaultShut",
                        Map.of("unlock", "device", "unlockCommand", List.of())),
                Arguments.of(
                        "no credential answers the need",
                        refusal(
                                HostGatherRefusal.Kind.MISSING_CENTRAL_TOKEN,
                                Map.of("need", NEED, "storeCommand", store)),
                        "MissingCentralToken",
                        Map.of("need", NEED, "storeCommand", store)),
                Arguments.of(
                        "a credential without its value",
                        refusal(
                                HostGatherRefusal.Kind.MISSING_CENTRAL_TOKEN,
                                Map.of("need", NEED, "storeCommand", store, "credential", "c")),
                        "MissingCentralToken",
                        Map.of("need", NEED, "storeCommand", store, "credential", "c")),
                Arguments.of(
                        "central refused the token, no evidence",
                        refusal(
                                HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED,
                                Map.of("need", NEED, "storeCommand", List.of())),
                        "CentralTokenRefused",
                        Map.of(
                                "need",
                                NEED,
                                "storeCommand",
                                List.of(),
                                "repository",
                                "",
                                "pushed",
                                List.of(),
                                "upToDate",
                                List.of())),
                Arguments.of(
                        "central refused the token, with its evidence",
                        refusal(
                                HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED,
                                Map.of(
                                        "need",
                                        NEED,
                                        "storeCommand",
                                        List.of(),
                                        "credential",
                                        "c",
                                        "repository",
                                        "second",
                                        "pushed",
                                        List.of("first"),
                                        "upToDate",
                                        List.of("third"),
                                        "forge",
                                        "central.example",
                                        "status",
                                        401)),
                        "CentralTokenRefused",
                        Map.of(
                                "need",
                                NEED,
                                "storeCommand",
                                List.of(),
                                "credential",
                                "c",
                                "repository",
                                "second",
                                "pushed",
                                List.of("first"),
                                "upToDate",
                                List.of("third"),
                                "forge",
                                "central.example",
                                "status",
                                401)),
                Arguments.of(
                        "every selected main is up to date",
                        refusal(
                                HostGatherRefusal.Kind.NOTHING_TO_PUSH,
                                Map.of("pushed", List.of(), "upToDate", List.of("first"))),
                        "NothingToPush",
                        Map.of("pushed", List.of(), "upToDate", List.of("first"))),
                Arguments.of(
                        "the issuer gave no token",
                        refusal(HostGatherRefusal.Kind.HOST_TOKEN, Map.of()),
                        "HostPushTokenUnavailable",
                        Map.of("reason", "issuer", "storeCommand", hostStore)),
                Arguments.of(
                        "another transfer holds the lock",
                        refusal(HostGatherRefusal.Kind.HOST_TOKEN, Map.of("reason", "busy")),
                        "HostPushTokenUnavailable",
                        Map.of("reason", "busy", "storeCommand", hostStore)),
                Arguments.of(
                        "a host token refusal of another reason",
                        refusal(
                                HostGatherRefusal.Kind.HOST_TOKEN,
                                Map.of("reason", "other", "storeCommand", List.of("x"))),
                        "HostPushTokenUnavailable",
                        Map.of("reason", "issuer", "storeCommand", hostStore)),
                Arguments.of(
                        "central refused the write",
                        refusal(
                                HostGatherRefusal.Kind.PUSH,
                                Map.of(
                                        "repository",
                                        "second",
                                        "reason",
                                        "reconcile",
                                        "branch",
                                        "central/main",
                                        "pushed",
                                        List.of("first"))),
                        "CentralPushRefused",
                        Map.of(
                                "repository",
                                "second",
                                "reason",
                                "reconcile",
                                "branch",
                                "central/main",
                                "pushed",
                                List.of("first"),
                                "upToDate",
                                List.of())),
                Arguments.of(
                        "a started write of unknown outcome",
                        refusal(
                                HostGatherRefusal.Kind.CANCELLED,
                                Map.of("repository", "second", "upToDate", List.of("first"))),
                        "CentralPushUncertain",
                        Map.of(
                                "repository",
                                "second",
                                "pushed",
                                List.of(),
                                "upToDate",
                                List.of("first"))),
                Arguments.of(
                        "a host refusal",
                        HostGatherRefusal.host("settings", 69, "the host's settings refuse"),
                        "HostPushRefused",
                        Map.of(
                                "reason",
                                "settings",
                                "code",
                                69,
                                "repository",
                                "",
                                "pushed",
                                List.of(),
                                "upToDate",
                                List.of())),
                Arguments.of(
                        "an unexpected failure",
                        new IllegalStateException("marker"),
                        "HostPushRefused",
                        Map.of(
                                "reason",
                                "unexpected",
                                "code",
                                70,
                                "repository",
                                "",
                                "pushed",
                                List.of(),
                                "upToDate",
                                List.of())));
    }

    // Harm: a client reads a refusal of a gathered push as another, or misses a field it shows.
    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    void eachRefusalOfAGatheredPushIsItsErrorWithItsFieldsStreamedOrNot(
            final String what,
            final RuntimeException refusal,
            final String error,
            final Map<String, Object> fields) {
        for (final boolean streaming : List.of(true, false)) {
            final GatePushToCentralTest.Captured replies =
                    new GatePushToCentralTest.Captured(streaming);
            final Outcome outcome;
            try {
                GateMethods.pushToCentral(
                        (progress, open) -> {
                            throw refusal;
                        },
                        replies);
                throw new AssertionError(what + " was answered, not refused");
            } catch (VarlinkException ex) {
                outcome = new Outcome(ex.getErrorName(), ex.getParameters());
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }

            assertThat(outcome)
                    .as(what + (streaming ? ", streamed" : ", not streamed"))
                    .isEqualTo(new Outcome(PoreloDaemon.INTERFACE + "." + error, fields));
            assertThat(replies.events).as("nothing answered before the refusal").isEmpty();
        }
    }

    // Harm: a streamed push sends progress that a one-shot caller would read as its answer.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPushAnswersItsProgressOnlyWhenStreamedAndThenItsResult(final boolean streaming)
            throws Exception {
        final GatePushToCentralTest.Captured replies =
                new GatePushToCentralTest.Captured(streaming);

        GateMethods.pushToCentral(
                (progress, open) -> {
                    progress.stage("first", "pushed");
                    return new org.fuin.porelo.app.project.HostGatherPush.Result(
                            List.of("first"), List.of("second"));
                },
                replies);

        final Map<String, Object> result =
                Map.of("pushed", List.of("first"), "upToDate", List.of("second"));
        assertThat(replies.events)
                .isEqualTo(
                        streaming
                                ? List.of(Map.of("repository", "first", "stage", "pushed"), result)
                                : List.of(result));
    }

    /** A shut vault's refusal, as the push says it for one unlock route. */
    private static HostGatherRefusal shut(final String route, final List<String> command) {
        final HostGatherRefusal refusal =
                HostGatherRefusal.vaultShut(
                        69,
                        "the vault is shut",
                        HostGatherRefusal.Unlock.valueOf(route.toUpperCase(java.util.Locale.ROOT)));
        // The route names its command itself; the one this pin expects must be that one.
        assertThat(refusal.unlock().command()).isEqualTo(command);
        return refusal;
    }

    private static HostGatherRefusal refusal(
            final HostGatherRefusal.Kind kind, final Map<String, Object> details) {
        return new HostGatherRefusal(kind, 69, "refused, marker", details);
    }

    /** A reply or a refusal, compared as a client sees either. */
    private record Outcome(@Nullable String error, Map<String, Object> fields) {}

    private static Outcome outcome(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        try {
            return new Outcome(
                    null,
                    client.call(
                            PoreloDaemon.INTERFACE + "." + method,
                            fields,
                            java.time.Duration.ofMinutes(1)));
        } catch (VarlinkException ex) {
            return new Outcome(ex.getErrorName(), new LinkedHashMap<>(ex.getParameters()));
        }
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context(), dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // Nothing runs: every call here is refused before a program would.
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
