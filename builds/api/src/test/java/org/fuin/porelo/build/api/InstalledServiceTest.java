package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The public base of every installed adapter's client, against adapters started as executables. */
class InstalledServiceTest {

    private static final String API = "https://forge.example/";

    /** A token as a caller lends it; a harmless marker. */
    private static final String TOKEN = "marker-token-value";

    @TempDir Path directory;

    /** Held, so the platform's logger keeps the handler while the test runs. */
    private final Logger log = Logger.getLogger(AdapterProcess.class.getName());

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    private final Handler recorder =
            new Handler() {
                @Override
                public void publish(final LogRecord entry) {
                    records.add(entry);
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };

    @BeforeEach
    void record() {
        log.addHandler(recorder);
    }

    @AfterEach
    void stopRecording() {
        log.removeHandler(recorder);
    }

    private List<String> logged() {
        return records.stream().map(LogRecord::getMessage).toList();
    }

    private String awaitLogged(final Predicate<String> wanted) throws InterruptedException {
        final long until = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < until) {
            for (final String each : logged()) {
                if (wanted.test(each)) {
                    return each;
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no such line was logged in 10 seconds: " + logged());
    }

    /** A subclass as another repository writes one: it names the service and asks. */
    private static final class Ledger extends InstalledService {

        Ledger(
                final @Nullable String implementation,
                final AdapterDirectory catalog,
                final Path socket) {
            super("ledger", implementation, catalog, socket, LimitFactors.DEFAULT);
        }

        Map<String, Object> tally(final @Nullable String token) {
            requireServes("tally");
            return call("org.fuin.porelo.Ledger1.Tally", parameters(API, token), token, false);
        }

        Map<String, Object> leak(final String token) {
            return call("org.fuin.porelo.Ledger1.Leak", parameters(API, token), token, false);
        }

        List<Map<String, Object>> count(
                final String method,
                final @Nullable String token,
                final long pause,
                final Duration eachReply) {
            return count(method, token, false, pause, 3, eachReply, 3);
        }

        List<Map<String, Object>> count(
                final String method,
                final @Nullable String token,
                final boolean write,
                final long pause,
                final int replies,
                final Duration eachReply,
                final int mostReplies) {
            final Map<String, Object> parameters = parameters(API, token);
            parameters.put("pause", pause);
            parameters.put("replies", replies);
            return callMore(
                    "org.fuin.porelo.Ledger1." + method,
                    parameters,
                    token,
                    write,
                    eachReply,
                    mostReplies);
        }

        /** Lends the token inside {@code access}, as a contract may nest it, never at the top. */
        List<Map<String, Object>> nested(final String method, final String token) {
            final Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("api", API);
            parameters.put("access", Map.of("token", token));
            parameters.put("pause", 0);
            parameters.put("replies", 3);
            return callMore(
                    "org.fuin.porelo.Ledger1." + method,
                    parameters,
                    token,
                    false,
                    Duration.ofSeconds(10),
                    3);
        }

        Map<String, Object> echo(final String token, final int pad) {
            final Map<String, Object> parameters = parameters(API, token);
            parameters.put("pad", pad);
            return call("org.fuin.porelo.Ledger1.Echo", parameters, token, false);
        }

        @Override
        protected RuntimeException outcomeUnknown() {
            return new IllegalStateException("unknown");
        }

        @Override
        protected @Nullable RuntimeException contractRefusal(
                final String errorName,
                final Map<String, Object> said,
                final @Nullable String token) {
            return null;
        }
    }

    @Test
    void theOnlyAdapterOfferingTheServiceIsTakenAndHandsBackItsDescribe() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThat(ledger.service()).isEqualTo("ledger");
            assertThat(ledger.implementation()).isEqualTo("alpha");
            assertThat(ledger.description().adapter()).isEqualTo("alpha");
            assertThat(ledger.serves("tally")).isTrue();
            assertThat(ledger.serves("other")).isFalse();
            assertThat(ledger.tally(null)).containsEntry("lent", false);
        }
    }

    @Test
    void twoOfferingAdaptersAndNoneNamedAreRefusedListingBothSortedByName() throws IOException {
        install("beta", "token", "1");
        install("alpha", "token", "1");
        assertThatThrownBy(() -> new Ledger(null, catalog(), directory.resolve("s.sock")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("ledger")
                .hasMessageContaining("alpha, beta")
                .hasMessageContaining("Name the one");
    }

    @Test
    void theNamedImplementationIsTakenAmongSeveral() throws IOException {
        install("alpha", "token", "1");
        install("beta", "token", "1");
        try (Ledger ledger = new Ledger("beta", catalog(), directory.resolve("s.sock"))) {
            assertThat(ledger.implementation()).isEqualTo("beta");
            assertThat(ledger.description().adapter()).isEqualTo("beta");
        }
    }

    @Test
    void anEmptyCatalogIsRefusedNamingTheService() {
        assertThatThrownBy(() -> new Ledger(null, catalog(), directory.resolve("s.sock")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("No installed adapter offers the ledger service");
    }

    @Test
    void aNamedAdapterThatIsNotInstalledIsRefused() throws IOException {
        install("alpha", "token", "1");
        assertThatThrownBy(() -> new Ledger("gamma", catalog(), directory.resolve("s.sock")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("gamma")
                .hasMessageContaining("not installed");
    }

    // Harm: an adapter that does not offer the service is started and asked for it, and the call
    // fails as a fault of the adapter instead of a refusal naming what is missing.
    @Test
    void anAdapterWhoseDescribeLacksTheServiceIsRefusedNamingIt() throws IOException {
        final Path home = directory.resolve("adapters").resolve("plain");
        Files.createDirectories(home);
        final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                file,
                "#!/bin/sh\ncat <<'EOF'\n"
                        + "{\"adapter\":\"plain\",\"services\":[{\"name\":\"other\",\"contract\":\"Anything\","
                        + "\"version\":1,\"functions\":[\"whatever\"],\"credentialKinds\":[]}]}\n"
                        + "EOF\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));

        assertThatThrownBy(() -> new Ledger("plain", catalog(), directory.resolve("s.sock")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("ledger");
    }

    @Test
    void aServiceNoPorelosContractHoldsIsListedUsableWhateverItsVersion() throws IOException {
        // Porelo does not know the ledger contract: its version is its kit's to hold.
        final Path home = directory.resolve("adapters").resolve("odd");
        Files.createDirectories(home);
        final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                file,
                "#!/bin/sh\ncat <<'EOF'\n"
                        + "{\"adapter\":\"odd\",\"services\":[{\"name\":\"ledger\",\"contract\":\"Anything\","
                        + "\"version\":7,\"functions\":[\"whatever\"],\"credentialKinds\":[]}]}\n"
                        + "EOF\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));

        assertThat(InstalledService.offering("ledger", catalog(), Duration.ofSeconds(30)))
                .singleElement()
                .satisfies(found -> assertThat(found.usable()).isTrue());
    }

    @Test
    void aTokenLentToAServiceThatNamesNoCredentialKindIsRefusedBeforeItIsSent() throws IOException {
        install("alpha", "", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThat(ledger.tally(null)).containsEntry("lent", false);
            assertThatThrownBy(() -> ledger.tally("marker"))
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED));
        }
    }

    @Test
    void aTokenIsLentToAServiceThatTakesOneAndIsInNoMessage() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThat(ledger.tally("marker")).containsEntry("lent", true);
            assertThatThrownBy(() -> ledger.leak("marker"))
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .contains("said [token]")
                                            .doesNotContain("marker"));
        }
    }

    // Harm: a caller of a service that answers in parts reads only the first part, or waits past
    // the end of the stream, and works on a partial answer.
    @Test
    void callMoreReturnsEveryReplyInOrderAndEndsAtTheLast() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThat(ledger.count("Count", "marker", 0, Duration.ofSeconds(10)))
                    .as("the three replies, in the order the adapter sent them")
                    .extracting(reply -> ((Number) reply.get("n")).intValue())
                    .containsExactly(1, 2, 3);
            assertThat(ledger.tally(null))
                    .as("the connection is ready for the next question after the stream")
                    .containsEntry("lent", false);
        }
    }

    // Harm: an adapter that stops answering in the middle of a stream holds its caller forever,
    // or leaves the rest of the stream to be read as the next question's answer.
    @Test
    void callMoreRefusesAReplyLaterThanItsDeadlineAndTheNextQuestionStartsTheAdapterAgain()
            throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.count("Count", null, 5_000, Duration.ofMillis(500)))
                    .as("the second reply comes later than each reply may take")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("did not answer within 0.5 seconds");
            assertThat(ledger.count("Count", null, 0, Duration.ofSeconds(10)))
                    .as("the next question gets its own whole answer")
                    .hasSize(3);
        }
    }

    @Test
    void callMoreKeepsTheLentTokenOutOfTheMessageOfAnAnsweredError() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.count("Leak", "marker", 0, Duration.ofSeconds(10)))
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .as("the adapter's text, with the token scrubbed")
                                            .contains("said [token]")
                                            .doesNotContain("marker"));
        }
    }

    @Test
    void callMoreRefusesATokenLentToAServiceThatNamesNoCredentialKindBeforeItIsSent()
            throws IOException {
        install("alpha", "", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.count("Count", "marker", 0, Duration.ofSeconds(10)))
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED));
        }
    }

    // Harm: an adapter that streams without end grows its caller's memory without bound.
    @Test
    void callMoreRefusesAReadBeyondItsBoundAndTheNextCallGetsItsWholeAnswer() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(
                            () ->
                                    ledger.count(
                                            "Count", TOKEN, false, 0, 5, Duration.ofSeconds(10), 3))
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .as("names the adapter, the method and the bound")
                                            .contains(AdapterDirectory.EXECUTABLE)
                                            .contains("org.fuin.porelo.Ledger1.Count")
                                            .contains("3")
                                            .doesNotContain(TOKEN));
            assertThat(ledger.count("Count", null, false, 0, 3, Duration.ofSeconds(10), 3))
                    .as("the rest of the refused stream is not read as the next answer")
                    .extracting(reply -> ((Number) reply.get("n")).intValue())
                    .containsExactly(1, 2, 3);
        }
    }

    // Harm: a write whose answer was lost after the adapter acted reads as an ordinary failure
    // and is sent again.
    @Test
    void callMoreTakesAWriteWhoseReplyComesLateAsOutcomeUnknown() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(
                            () ->
                                    ledger.count(
                                            "Count",
                                            null,
                                            true,
                                            5_000,
                                            3,
                                            Duration.ofMillis(500),
                                            3))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unknown");
        }
    }

    // Harm: a write whose stream was cut off at the bound reads as an ordinary failure and is sent
    // again, though the adapter may have acted.
    @Test
    void callMoreTakesAWriteBeyondItsBoundAsOutcomeUnknown() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(
                            () ->
                                    ledger.count(
                                            "Count", null, true, 0, 5, Duration.ofSeconds(10), 3))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unknown");
        }
    }

    // Harm: a caller that asks for no reply at all has every call refused after it was sent.
    @Test
    void callMoreRefusesABoundBelowOneBeforeAnythingIsSent() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(
                            () ->
                                    ledger.count(
                                            "Count", null, false, 0, 3, Duration.ofSeconds(10), 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // Harm: a token a contract nests below the top level reaches the caller's message in clear.
    @Test
    void callMoreKeepsANestedTokenOutOfTheMessageOfAnAnsweredError() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.nested("Leak", TOKEN))
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .contains("said [token]")
                                            .doesNotContain(TOKEN));
        }
    }

    // Harm: a nested token is sent to an adapter whose service takes none.
    @Test
    void callMoreRefusesANestedTokenLentToAServiceThatNamesNoCredentialKindBeforeItIsSent()
            throws IOException {
        install("alpha", "", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.nested("Count", TOKEN))
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED));
        }
    }

    // Harm: an adapter, or a library in it, prints the token it was lent, and the token lands in
    // the calling service's log.
    @Test
    void aLineTheAdapterWritesWithTheLentTokenReachesTheLogWithTheTokenScrubbed() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(TOKEN, 3);
            final String line = awaitLogged(each -> each.contains("xxx"));

            assertThat(line).contains("xxx[token]");
            assertThat(logged()).noneSatisfy(each -> assertThat(each).contains(TOKEN));
        }
    }

    // Harm: a token that crosses the point where a long line is cut leaves its first characters
    // in the caller's log.
    @Test
    void aLineCutWhereTheLentTokenBeginsLeavesNoPrefixOfIt() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(TOKEN, AdapterProcess.LINE_LIMIT - 5);
            final String line = awaitLogged(each -> each.contains("x".repeat(100)));

            assertThat(line)
                    .as("a line keeps its bound")
                    .hasSizeLessThanOrEqualTo(
                            AdapterDirectory.EXECUTABLE.length()
                                    + 2
                                    + AdapterProcess.LINE_LIMIT
                                    + AdapterProcess.CUT.length());
            assertThat(logged())
                    .noneSatisfy(each -> assertThat(each).contains(TOKEN.substring(0, 5)));
        }
    }

    @Test
    void offeringListsEveryAdapterOfTheServiceWithoutStartingAny() throws IOException {
        install("beta", "token", "1");
        install("alpha", "token", "1");
        assertThat(InstalledService.offering("ledger", catalog(), Duration.ofSeconds(30)))
                .extracting(AdapterDirectory.Found::name)
                .containsExactly("alpha", "beta");
        assertThat(InstalledService.offering("unrelated", catalog(), Duration.ofSeconds(30)))
                .isEmpty();
    }

    @Test
    void theAccountsCatalogLooksUnderThePorelosDataDirectoryThenThePackagedOne() {
        assertThat(AdapterDirectory.account().roots())
                .hasSize(2)
                .element(0)
                .satisfies(
                        root -> {
                            assertThat(root.getFileName()).hasToString("adapters");
                            assertThat(root.getParent().getFileName()).hasToString("porelo");
                        });
        assertThat(AdapterDirectory.account().roots().get(1)).isEqualTo(AdapterDirectory.PACKAGED);
    }

    @Test
    void theShapeOtherRepositoriesCompileAgainstIsPublic() throws NoSuchMethodException {
        assertThat(Modifier.isPublic(InstalledService.class.getModifiers())).isTrue();
        assertThat(Modifier.isAbstract(InstalledService.class.getModifiers())).isTrue();
        assertThat(
                        Modifier.isPublic(
                                InstalledService.class
                                        .getDeclaredMethod(
                                                "callMore",
                                                String.class,
                                                Map.class,
                                                String.class,
                                                boolean.class,
                                                Duration.class,
                                                int.class)
                                        .getModifiers()))
                .as("a caller outside this package streams through the started adapter")
                .isTrue();
        assertThat(Modifier.isPublic(AdapterText.class.getModifiers())).isTrue();
        assertThat(
                        Modifier.isPublic(
                                AdapterText.class
                                        .getDeclaredMethod("shown", Object.class, String.class)
                                        .getModifiers()))
                .isTrue();
        assertThat(AdapterText.shown("a marker b", "marker")).isEqualTo("a [token] b");
    }

    @Test
    void aFilterThatLeavesOutAMandatoryFunctionIsListedRefused() throws IOException {
        final Path home = directory.resolve("adapters").resolve("sieve");
        Files.createDirectories(home);
        final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                file,
                "#!/bin/sh\ncat <<'EOF'\n"
                        + "{\"adapter\":\"sieve\",\"services\":[{\"name\":\"filter\",\"contract\":\"Filter\","
                        + "\"version\":1,\"functions\":[\"mailbox\",\"inbound\"],\"credentialKinds\":[]}]}\n"
                        + "EOF\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));

        assertThat(InstalledService.offering("filter", catalog(), Duration.ofSeconds(30)))
                .singleElement()
                .satisfies(
                        found -> {
                            assertThat(found.usable()).isFalse();
                            assertThat(found.refusal()).contains("screen");
                        });
    }

    private AdapterDirectory catalog() {
        return new AdapterDirectory(List.of(directory.resolve("adapters")));
    }

    private void install(final String name, final String kinds, final String version)
            throws IOException {
        final Path home = directory.resolve("adapters").resolve(name);
        Files.createDirectories(home);
        final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + FakeLedgerAdapter.NAME
                        + "='"
                        + name
                        + "' "
                        + FakeLedgerAdapter.KINDS
                        + "='"
                        + kinds
                        + "' "
                        + FakeLedgerAdapter.VERSION
                        + "='"
                        + version
                        + "' "
                        + "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + FakeLedgerAdapter.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }
}
