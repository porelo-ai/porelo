package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.build.api.FakeLedgerAdapter.Members;
import org.fuin.porelo.build.api.FakeLedgerAdapter.Operation;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.TraceContext;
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

    /** A line that says how many lines were dropped. */
    private static final Pattern DROPPED = Pattern.compile(": \\[(\\d+) lines dropped\\]$");

    @TempDir Path directory;

    /** Held, so the platform's logger keeps the handler while the test runs. */
    private final Logger log = Logger.getLogger(AdapterOutput.class.getName());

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
            this(implementation, catalog, socket, LimitFactors.DEFAULT);
        }

        Ledger(
                final @Nullable String implementation,
                final AdapterDirectory catalog,
                final Path socket,
                final LimitFactors limits) {
            super("ledger", implementation, catalog, socket, limits);
        }

        Ledger(final AdapterDirectory catalog, final Path socket, final ClientTracer tracer) {
            super("ledger", null, catalog, socket, LimitFactors.DEFAULT, tracer);
        }

        private static Map<String, Object> parameters(
                final String api, final @Nullable String token) {
            final Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("api", api);
            if (token != null) {
                parameters.put("token", token);
            }
            return parameters;
        }

        Map<String, Object> tally(final @Nullable String token) {
            requireServes("tally");
            return callOnce(this::asked, Operation.TALLY, parameters(API, token), token, false);
        }

        Map<String, Object> leak(final String token) {
            return callOnce(this::asked, Operation.LEAK, parameters(API, token), token, false);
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
                    this::asked,
                    Operation.named(method),
                    parameters,
                    token,
                    write,
                    eachReply,
                    null,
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
                    this::asked,
                    Operation.named(method),
                    parameters,
                    token,
                    false,
                    Duration.ofSeconds(10),
                    null,
                    3);
        }

        Map<String, Object> echo(final String token, final int pad) {
            return echo(token, token, pad, 1, 1, true);
        }

        Map<String, Object> echo(
                final @Nullable String token,
                final String text,
                final int pad,
                final int times,
                final int lines,
                final boolean end) {
            final Map<String, Object> parameters = parameters(API, token);
            parameters.put("text", text);
            parameters.put("pad", pad);
            parameters.put("times", times);
            parameters.put("lines", lines);
            parameters.put("end", end);
            return callOnce(this::asked, Operation.ECHO, parameters, token, false);
        }

        Map<String, Object> hold(final String tag, final String gate, final Path journal) {
            return callOnce(this::asked, Operation.HOLD, held(tag, gate, journal), null, false);
        }

        List<Map<String, Object>> holdMore(
                final String tag,
                final String gate,
                final Path journal,
                final boolean write,
                final Duration eachReply) {
            return callMore(
                    this::asked,
                    Operation.HOLD,
                    held(tag, gate, journal),
                    null,
                    write,
                    eachReply,
                    null,
                    1);
        }

        private static Map<String, Object> held(
                final String tag, final String gate, final Path journal) {
            final Map<String, Object> parameters = parameters(API, null);
            parameters.put("tag", tag);
            parameters.put("gate", gate);
            parameters.put("journal", journal.toString());
            return parameters;
        }

        <T> T ask(final @Nullable String token, final boolean write, final Question<T> question) {
            return asked(token, write, question);
        }

        Line open() {
            return line();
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
            return "Refused".equals(errorName)
                    ? new IllegalArgumentException("refused " + said)
                    : null;
        }
    }

    /** A connection a question is asked on: the service's own, or a line's. */
    @FunctionalInterface
    private interface Asking {

        <T> T asked(@Nullable String token, boolean write, InstalledService.Question<T> question);
    }

    /** Asks a call answered once, as a generated client does. */
    private static Map<String, Object> callOnce(
            final Asking on,
            final Operation operation,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write) {
        return on.asked(
                token,
                write,
                http ->
                        http.call(
                                        operation,
                                        new Members(parameters),
                                        Members::read,
                                        new Limits(
                                                null,
                                                Duration.ofSeconds(330),
                                                null,
                                                InstalledService.LARGEST_ANSWER))
                                .value()
                                .members());
    }

    /** Asks a call answered as a stream, as a generated client does. */
    private static List<Map<String, Object>> callMore(
            final Asking on,
            final Operation operation,
            final Map<String, Object> parameters,
            final @Nullable String token,
            final boolean write,
            final Duration eachReply,
            final @Nullable Duration total,
            final int mostReplies) {
        return on.asked(
                token,
                write,
                http -> {
                    final List<Map<String, Object>> replies = new ArrayList<>();
                    final HttpClient.Answered<Members> last =
                            http.stream(
                                    operation,
                                    new Members(parameters),
                                    Members::read,
                                    new Limits(
                                            eachReply,
                                            total,
                                            (long) mostReplies,
                                            InstalledService.LARGEST_ANSWER),
                                    each -> replies.add(each.value().members()));
                    replies.add(last.value().members());
                    return replies;
                });
    }

    @Test
    void aTracedCallAndTheAdaptersExtraServiceItAsksAreOneTrace() throws Exception {
        final String trace = "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01";
        final Path journal = directory.resolve("journal");
        final Path home = Files.createDirectories(directory.resolve("adapters").resolve("traced"));
        Launcher.write(
                home.resolve(AdapterDirectory.EXECUTABLE),
                Map.of(
                        FakeLedgerAdapter.NAME,
                        "traced",
                        FakeLedgerAdapter.KINDS,
                        "",
                        FakeLedgerAdapter.VERSION,
                        "1",
                        TracedLedgerAdapter.JOURNAL,
                        journal.toString()),
                TracedLedgerAdapter.class);
        final List<String> asked = new CopyOnWriteArrayList<>();
        final ClientTracer tracer =
                operation -> {
                    asked.add(operation.call());
                    return new ClientCall() {
                        @Override
                        public TraceContext trace() {
                            return new TraceContext(trace, null);
                        }

                        @Override
                        public void ended(final @Nullable String error) {}
                    };
                };

        try (Ledger ledger = new Ledger(catalog(), directory.resolve("s.sock"), tracer)) {
            ledger.tally(null);
        }

        assertThat(Files.readAllLines(journal))
                .as(
                        "asked to describe itself it opens none; serving, it is opened before the"
                                + " adapter is made, once each, and ended when it is stopped")
                .containsExactly("made off", "opened", "made on", "Tally " + trace, "ended on");
        assertThat(asked).containsExactly("Describe", "Tally");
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
                    .hasMessageContaining("did not answer in time");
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
                    .as("five replies come where three are taken")
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .as("names the adapter and what was wrong")
                                            .contains(AdapterDirectory.EXECUTABLE)
                                            .contains("answered more often than is taken")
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
                    .as("the second reply of a write comes later than each reply may take")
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
                    .as("five replies of a write come where three are taken")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unknown");
        }
    }

    // Harm: a token reaches a service that says it takes none, sent before anybody checked.
    @Test
    void aTokenOfAKindTheServiceDoesNotTakeIsRefusedBeforeTheQuestionRuns() throws IOException {
        install("alpha", "", "1");
        final AtomicInteger ran = new AtomicInteger();
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line line = ledger.open()) {
            for (final Asking on : List.<Asking>of(ledger::ask, line::asked)) {
                assertThatThrownBy(() -> on.asked(TOKEN, true, http -> ran.incrementAndGet()))
                        .isInstanceOfSatisfying(
                                AdapterRefused.class,
                                refused ->
                                        assertThat(refused.reason())
                                                .isEqualTo(
                                                        AdapterRefused.Reason
                                                                .CREDENTIAL_KIND_REFUSED));
            }
            assertThat(ran).as("no question ran").hasValue(0);
        }
    }

    // Harm: a write whose answer nobody could read is made again, or its rest is read as the
    // answer of the next question.
    @Test
    void aQuestionThatBreaksOffDropsItsConnectionAndIsUnknownForAWrite() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line line = ledger.open()) {
            final List<HttpClient> connections = new ArrayList<>();
            assertThatThrownBy(
                            () ->
                                    line.asked(
                                            TOKEN,
                                            false,
                                            http -> {
                                                connections.add(http);
                                                throw new IllegalArgumentException("not " + TOKEN);
                                            }))
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("[token]")
                    .hasMessageNotContaining(TOKEN)
                    .hasNoCause();
            assertThatThrownBy(
                            () ->
                                    line.asked(
                                            TOKEN,
                                            true,
                                            http -> {
                                                connections.add(http);
                                                throw new IllegalArgumentException("not " + TOKEN);
                                            }))
                    .isExactlyInstanceOf(ledger.outcomeUnknown().getClass())
                    .hasNoCause();
            for (int n = 0; n < 2; n++) {
                assertThatThrownBy(
                                () ->
                                        line.asked(
                                                null,
                                                true,
                                                http -> {
                                                    connections.add(http);
                                                    throw new ContractException(
                                                            "Refused", 403, Map.of());
                                                }))
                        .as("an error of the contract")
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("refused {}");
            }
            assertThat(connections.get(1))
                    .as("a new one after a break")
                    .isNotSameAs(connections.get(0));
            assertThat(connections.get(2))
                    .as("a new one after a break")
                    .isNotSameAs(connections.get(1));
            assertThat(connections.get(3))
                    .as("the same one after an error of the contract")
                    .isSameAs(connections.get(2));
        }
    }

    // Harm: a token a contract nests below the top level reaches the caller's message in clear.
    @Test
    void callMoreKeepsANestedTokenOutOfTheMessageOfAnAnsweredError() throws IOException {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertThatThrownBy(() -> ledger.nested("Leak", TOKEN))
                    .as("the adapter answers an error holding the nested token")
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
                    .as("the service names no credential kind token")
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
    void aTokenCrossingTheCutOfALongLineIsScrubbedBeforeTheLineIsCut() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(TOKEN, AdapterOutput.LINE_LIMIT - 5);
            final String line = awaitLogged(each -> each.contains("x".repeat(100)));

            assertThat(line)
                    .as("a line keeps its bound")
                    .hasSizeLessThanOrEqualTo(
                            AdapterDirectory.EXECUTABLE.length()
                                    + 2
                                    + AdapterOutput.LINE_LIMIT
                                    + AdapterOutput.CUT.length());
            assertThat(logged())
                    .noneSatisfy(each -> assertThat(each).contains(TOKEN.substring(0, 5)));
        }
    }

    // Harm: a line read only in part ends inside a token; the tokens before it shrink to their
    // stand-in, so the token's start moves within the bound and reaches the caller's log.
    @Test
    void aLineReadOnlyInPartInsideATokenLeavesNoPrefixOfIt() throws Exception {
        final String token = "marker-long-value-" + "m".repeat(82);
        final int window = AdapterOutput.LINE_LIMIT + AdapterOutput.READ_MARGIN;
        // The pad puts the end of the read window in the middle of a token.
        final int pad = (window - token.length() / 2) % token.length();
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(token, token, pad, (window - pad) / token.length() + 2, 1, true);
            final String line = awaitLogged(each -> each.contains(AdapterOutput.TOKEN));

            assertThat(line).as("the line was read in part").endsWith(AdapterOutput.CUT);
            assertThat(logged())
                    .noneSatisfy(each -> assertThat(each).contains(token.substring(0, 5)));
        }
    }

    // Harm: a token lent while the adapter is in the middle of writing a line reaches the log in
    // clear, since it was not known when the line began.
    @Test
    void aTokenLentWhileALineIsBeingWrittenIsScrubbedFromIt() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(null, "begun-", 0, 1, 1, false);
            ledger.echo(TOKEN, TOKEN, 0, 1, 1, true);
            final String line = awaitLogged(each -> each.contains("begun-"));

            assertThat(line).endsWith(": begun-[token]");
        }
    }

    // Harm: two lent tokens that overlap in a line leave the start of one in the log.
    @Test
    void overlappingTokensAreScrubbedAsOneSpan() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.tally("marker-left-shared");
            ledger.tally("shared-right-marker");
            ledger.echo(null, "said marker-left-shared-right-marker", 0, 1, 1, true);
            final String line = awaitLogged(each -> each.contains("said "));

            assertThat(line).endsWith(": said [token]");
        }
    }

    // Harm: tokens lent over a long run are all kept, so the remembered set grows without bound;
    // or the newest is the one forgotten and reaches the log in clear.
    @Test
    void theSeventeenthDistinctTokenPushesOutTheOldest() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            for (int n = 1; n <= AdapterProcess.MOST_LENT + 1; n++) {
                ledger.tally("marker-a%02d".formatted(n));
            }
            ledger.echo(null, "first marker-a01 last marker-a17", 0, 1, 1, true);
            final String line = awaitLogged(each -> each.contains("first "));

            assertThat(line)
                    .as("the oldest is forgotten, the newest scrubbed")
                    .endsWith(": first marker-a01 last [token]");
        }
    }

    // Harm: an adapter that writes without end floods the calling service's log.
    @Test
    void aBurstOfLinesIsLoggedUpToTheBoundAndTheRestCountedAsDropped() throws Exception {
        final int burst = 4 * AdapterOutput.LINES_PER_MINUTE;
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            ledger.echo(null, "burst", 3, 1, burst, true);
            final long until = System.nanoTime() + 20_000_000_000L;
            while (burstLines() + droppedLines() < burst && System.nanoTime() < until) {
                Thread.sleep(50);
            }

            assertThat(burstLines() + droppedLines())
                    .as("every line is either logged or counted as dropped")
                    .isEqualTo(burst);
            assertThat(burstLines())
                    .as("no more lines are logged than the bound")
                    .isLessThanOrEqualTo(AdapterOutput.LINES_PER_MINUTE);
        }
    }

    // Harm: a log sink that blocks stops the reader of the adapter's output; the adapter's pipe
    // fills and the adapter stops answering.
    @Test
    void aBlockingLogSinkDoesNotStopTheAdapterFromAnswering() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final Handler blocking =
                new Handler() {
                    @Override
                    public void publish(final LogRecord entry) {
                        try {
                            release.await();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        install("alpha", "token", "1");
        log.addHandler(blocking);
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            assertTimeoutPreemptively(
                    Duration.ofSeconds(60),
                    () -> {
                        ledger.echo(
                                null, "block", 600, 1, 4 * AdapterOutput.LINES_PER_MINUTE, true);
                        assertThat(ledger.tally(null))
                                .as("the adapter answers while its output is not logged")
                                .containsEntry("lent", false);
                    });
        } finally {
            log.removeHandler(blocking);
            release.countDown();
        }
    }

    // Harm: two callers put their questions on the adapter's one connection at once; their replies
    // mix, the read fails, and the adapter is ended under both.
    @Test
    void aSecondCallerWaitsUntilTheFirstHasItsAnswerAndEachGetsItsOwn() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            final FutureTask<Map<String, Object>> first =
                    new FutureTask<>(() -> ledger.hold("first", gate.toString(), journal));
            Thread.ofPlatform().daemon().start(first);
            awaitJournal(journal, "received first");
            final FutureTask<Map<String, Object>> second =
                    new FutureTask<>(() -> ledger.hold("second", "", journal));
            awaitWaiting(Thread.ofVirtual().start(second));

            assertThat(journal(journal))
                    .as("the second question is not out while the first is held")
                    .containsExactly("received first");
            Files.createFile(gate);

            assertThat(first.get(60, TimeUnit.SECONDS))
                    .as("the first caller gets its own answer")
                    .containsEntry("tag", "first");
            assertThat(second.get(60, TimeUnit.SECONDS))
                    .as("the second caller gets its own answer")
                    .containsEntry("tag", "second");
            assertThat(journal(journal))
                    .as("the adapter had one question out at a time")
                    .containsExactly(
                            "received first",
                            "answered first",
                            "received second",
                            "answered second");
            assertThat(pids(journal)).as("on one adapter, never ended").hasSize(1);
        }
    }

    // Harm: a close that ends a hung call let the caller waiting behind it start the adapter again,
    // and that process outlived the service that was closed.
    @Test
    void aCallerWaitingWhileTheServiceIsClosedStartsNoAdapterAgain() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("never-opened");
        final Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
        try {
            final FutureTask<Map<String, Object>> first =
                    new FutureTask<>(() -> ledger.hold("first", gate.toString(), journal));
            Thread.ofPlatform().daemon().start(first);
            awaitJournal(journal, "received first");
            final FutureTask<Map<String, Object>> second =
                    new FutureTask<>(() -> ledger.hold("second", "", journal));
            awaitWaiting(Thread.ofVirtual().start(second));

            ledger.close();

            assertThatThrownBy(() -> first.get(60, TimeUnit.SECONDS))
                    .as("the held call ends with the service")
                    .isInstanceOf(java.util.concurrent.ExecutionException.class);
            assertThatThrownBy(() -> second.get(60, TimeUnit.SECONDS))
                    .as("the waiting call is refused, not sent on a new adapter")
                    .isInstanceOf(java.util.concurrent.ExecutionException.class);
            assertThat(journal(journal))
                    .as("no adapter was started again after the close")
                    .containsExactly("received first");
        } finally {
            ledger.close();
        }
    }

    // Harm: a read that times out ends the adapter under a write waiting behind it, and the write,
    // never sent, is taken as Unknown.
    @Test
    void aReadThatTimesOutBesideAWaitingWriteLeavesTheWriteAnsweredOnTheRestartedAdapter()
            throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("never-opened");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            final FutureTask<List<Map<String, Object>>> read =
                    new FutureTask<>(
                            () ->
                                    ledger.holdMore(
                                            "read",
                                            gate.toString(),
                                            journal,
                                            false,
                                            Duration.ofSeconds(2)));
            Thread.ofPlatform().daemon().start(read);
            awaitJournal(journal, "received read");
            final FutureTask<List<Map<String, Object>>> write =
                    new FutureTask<>(
                            () ->
                                    ledger.holdMore(
                                            "write", "", journal, true, Duration.ofSeconds(30)));
            awaitWaiting(Thread.ofVirtual().start(write));

            assertThatThrownBy(() -> read.get(60, TimeUnit.SECONDS))
                    .as("the read is refused at its own limit")
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("did not answer in time");
            assertThat(write.get(60, TimeUnit.SECONDS))
                    .as("the write is sent and answered, never Unknown")
                    .singleElement()
                    .satisfies(reply -> assertThat(reply).containsEntry("tag", "write"));
            assertThat(journal(journal))
                    .as("the write reached the adapter only after the read was given up")
                    .containsExactly("received read", "received write", "answered write");
            assertThat(pids(journal))
                    .as("the adapter was ended once, and the write answered by the restarted one")
                    .hasSize(2);
        }
    }

    // Harm: a short question of one caller waits until the long one of another has ended.
    @Test
    void aQuestionOnAnotherLineIsAnsweredByTheSameProcessWhileOneIsHeld() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open();
                InstalledService.Line two = ledger.open()) {
            final FutureTask<Map<String, Object>> held =
                    asking(() -> hold(one, "held", gate.toString(), journal, false));
            awaitJournal(journal, "received held");

            assertThat(hold(two, "other", "", journal, false)).containsEntry("tag", "other");
            assertThat(ledger.hold("own", "", journal)).containsEntry("tag", "own");
            assertThat(held.isDone()).as("the first question is still held").isFalse();
            Files.createFile(gate);

            assertThat(held.get(60, TimeUnit.SECONDS)).containsEntry("tag", "held");
            assertThat(pids(journal)).as("one process answered all").hasSize(1);
        }
    }

    // Harm: a break on one line ends the process under a write of another, whose outcome is then
    // unknown.
    @Test
    void aLineThatBreaksLeavesAnotherLinesQuestionWholeAndAsksTheSameProcessNext()
            throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        final String never = directory.resolve("never-opened").toString();
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open();
                InstalledService.Line two = ledger.open()) {
            final FutureTask<Map<String, Object>> held =
                    asking(() -> hold(one, "held", gate.toString(), journal, true));
            awaitJournal(journal, "received held");

            assertThatThrownBy(() -> count(two, 5_000, 3, Duration.ofMillis(500), null, 3))
                    .as("a reply that does not come in time")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("did not answer in time");
            assertThat(hold(two, "after a time-out", "", journal, false)).hasSize(1);
            assertThatThrownBy(() -> count(two, 0, 5, Duration.ofSeconds(10), null, 3))
                    .as("more replies than are taken")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("answered more often than is taken");
            assertThat(hold(two, "after too many", "", journal, false)).hasSize(1);
            assertThatThrownBy(
                            () ->
                                    callOnce(
                                            two::asked,
                                            Operation.FLOOD,
                                            Map.of("api", API),
                                            null,
                                            true))
                    .as("a write whose answer cannot be read")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unknown");
            assertThat(hold(two, "after an unreadable one", "", journal, false)).hasSize(1);
            assertThatThrownBy(
                            () ->
                                    ledger.holdMore(
                                            "own", never, journal, false, Duration.ofMillis(500)))
                    .as("a break on the service's own line, once a line was opened")
                    .isInstanceOf(BuildReaderException.class);
            assertThat(ledger.hold("own after", "", journal)).hasSize(1);
            Files.createFile(gate);

            assertThat(held.get(60, TimeUnit.SECONDS)).containsEntry("tag", "held");
            assertThat(pids(journal)).as("the process was never ended").hasSize(1);
        }
    }

    // Harm: each line that finds the process gone starts one of its own and ends the others'.
    @Test
    void linesThatFindTheProcessEndedStartItAgainOnce() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"))) {
            final List<InstalledService.Line> lines =
                    java.util.stream.Stream.generate(ledger::open).limit(4).toList();
            for (final InstalledService.Line each : lines) {
                hold(each, "before", "", journal, false);
            }
            final long first = Long.parseLong(pids(journal).iterator().next());
            final ProcessHandle process = ProcessHandle.of(first).orElseThrow();
            process.destroyForcibly();
            process.onExit().get(60, TimeUnit.SECONDS);

            final List<FutureTask<Map<String, Object>>> asked =
                    lines.stream()
                            .map(each -> asking(() -> hold(each, "after", "", journal, true)))
                            .toList();
            for (final FutureTask<Map<String, Object>> each : asked) {
                assertThat(each.get(60, TimeUnit.SECONDS)).containsEntry("tag", "after");
            }
            assertThat(pids(journal)).as("started again once for all").hasSize(2);
        }
    }

    // Harm: an adapter that hangs holds every later question until its limit, for good.
    @Test
    void aProcessThatAnswersNoDescribeIsStartedAgainAndAWriteUnderWayOnItIsUnknown()
            throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("never-opened");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open();
                InstalledService.Line two = ledger.open()) {
            final FutureTask<Map<String, Object>> write =
                    asking(() -> hold(one, "write", gate.toString(), journal, true));
            awaitJournal(journal, "received write");
            final String first = pids(journal).iterator().next();
            assertThat(new ProcessBuilder("kill", "-STOP", first).start().waitFor()).isZero();

            assertThat(hold(two, "next", "", journal, true))
                    .as("sent to the process started again, and answered")
                    .containsEntry("tag", "next");
            assertThatThrownBy(() -> write.get(60, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unknown");
            assertThat(pids(journal)).hasSize(2);
        }
    }

    // Harm: an adapter that answers nothing any more is reported as one whose answer is broken.
    @Test
    void anAdapterThatIsStartedAgainAndNeverReadyGaveNoAnswer() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        try (Ledger ledger =
                        new Ledger(
                                null,
                                catalog(),
                                directory.resolve("s.sock"),
                                LimitFactors.parse("machines=0.5"));
                InstalledService.Line line = ledger.open()) {
            hold(line, "before", "", journal, false);
            Files.writeString(
                    directory.resolve("adapters/alpha").resolve(AdapterDirectory.EXECUTABLE),
                    "#!/bin/sh\nexec sleep 600\n");
            final ProcessHandle process =
                    ProcessHandle.of(Long.parseLong(pids(journal).iterator().next())).orElseThrow();
            process.destroyForcibly();
            process.onExit().get(60, TimeUnit.SECONDS);

            assertThatThrownBy(() -> hold(line, "after", "", journal, false))
                    .hasMessageContaining("did not answer within")
                    .isInstanceOfSatisfying(
                            BuildReaderException.class,
                            ex -> assertThat(ex.unanswered()).as("no answer came").isTrue());
        }
    }

    // Harm: an adapter that keeps sending replies holds its caller without end.
    @Test
    void aStreamWhoseRepliesKeepComingEndsAtItsTotalLimit() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open()) {
            final long since = System.nanoTime();
            assertThatThrownBy(
                            () ->
                                    count(
                                            one,
                                            100,
                                            600,
                                            Duration.ofSeconds(10),
                                            Duration.ofSeconds(1),
                                            600))
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("did not answer in time");
            assertThat(Duration.ofNanos(System.nanoTime() - since))
                    .as("long before the 60 seconds the stream would take")
                    .isLessThan(Duration.ofSeconds(30));
            assertThat(count(one, 0, 3, Duration.ofSeconds(10), Duration.ofSeconds(60), 3))
                    .as("within its limit the stream is whole")
                    .hasSize(3);
        }
    }

    // Harm: a token in use is pushed out by those of other lines and reaches the log in clear.
    @Test
    void theTokensOfAQuestionUnderWayAndOfOneBrokenOffStayScrubbedHoweverManyFollow()
            throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open();
                InstalledService.Line two = ledger.open()) {
            final Map<String, Object> parameters = Ledger.held("held", gate.toString(), journal);
            assertThatThrownBy(
                            () ->
                                    callMore(
                                            two::asked,
                                            Operation.HOLD,
                                            parameters,
                                            "marker-broken-off",
                                            false,
                                            Duration.ofMillis(500),
                                            null,
                                            1))
                    .isInstanceOf(BuildReaderException.class);
            final FutureTask<Map<String, Object>> held =
                    asking(
                            () ->
                                    callOnce(
                                            one::asked,
                                            Operation.HOLD,
                                            Ledger.held("under way", gate.toString(), journal),
                                            "marker-under-way",
                                            false));
            awaitJournal(journal, "received under way");
            for (int n = 1; n <= AdapterProcess.MOST_LENT + 1; n++) {
                ledger.tally("marker-a%02d".formatted(n));
            }
            ledger.echo(null, "said marker-broken-off marker-under-way", 0, 1, 1, true);

            assertThat(awaitLogged(each -> each.contains("said ")))
                    .endsWith(": said [token] [token]");
            Files.createFile(gate);
            held.get(60, TimeUnit.SECONDS);
        }
    }

    // Harm: an adapter that runs for weeks keeps the token of every question that ever broke off.
    @Test
    void theTokensOfQuestionsBrokenOffAreKeptUpToTheirBound() throws Exception {
        install("alpha", "token", "1");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open()) {
            final int broken = AdapterProcess.MOST_BROKEN_OFF + AdapterProcess.MOST_LENT + 1;
            for (int n = 1; n <= broken; n++) {
                final String token = "marker-b%02d".formatted(n);
                assertThatThrownBy(
                                () ->
                                        callMore(
                                                one::asked,
                                                Operation.COUNT,
                                                Map.of("api", API, "pause", 0, "replies", 3),
                                                token,
                                                false,
                                                Duration.ofSeconds(10),
                                                null,
                                                1))
                        .isInstanceOf(BuildReaderException.class);
            }
            ledger.echo(null, "first marker-b01 next marker-b18", 0, 1, 1, true);

            assertThat(awaitLogged(each -> each.contains("first ")))
                    .as("the oldest is forgotten, one within the bound scrubbed")
                    .endsWith(": first marker-b01 next [token]");
        }
    }

    // Harm: a closed service leaves a caller waiting, or a line starts the adapter again.
    @Test
    void closingTheServiceEndsTheHeldQuestionOfEveryLineAndNoneStartsItAgain() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final String never = directory.resolve("never-opened").toString();
        final Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
        try {
            final InstalledService.Line one = ledger.open();
            final InstalledService.Line two = ledger.open();
            final List<FutureTask<Map<String, Object>>> held =
                    List.of(
                            asking(() -> hold(one, "one", never, journal, true)),
                            asking(() -> hold(two, "two", never, journal, true)));
            awaitJournal(journal, "received one");
            awaitJournal(journal, "received two");

            ledger.close();

            for (final FutureTask<Map<String, Object>> each : held) {
                assertThatThrownBy(() -> each.get(20, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .cause()
                        .hasMessage("unknown");
            }
            for (final InstalledService.Line each : List.of(one, two, ledger.open())) {
                assertThatThrownBy(() -> hold(each, "late", "", journal, true))
                        .as("a write never sent is refused, not unknown")
                        .isInstanceOf(BuildReaderException.class)
                        .hasMessageContaining("was closed before");
            }
            assertThat(journal(journal)).containsExactlyInAnyOrder("received one", "received two");
        } finally {
            ledger.close();
        }
    }

    // Harm: closing one line cuts the write of another, or leaves its own caller waiting.
    @Test
    void closingALineEndsItsOwnQuestionAloneAndRefusesTheNext() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line other = ledger.open()) {
            final InstalledService.Line closing = ledger.open();
            final FutureTask<Map<String, Object>> whole =
                    asking(() -> hold(other, "whole", gate.toString(), journal, true));
            final FutureTask<Map<String, Object>> cut =
                    asking(() -> hold(closing, "cut", gate.toString(), journal, true));
            awaitJournal(journal, "received whole");
            awaitJournal(journal, "received cut");

            closing.close();

            assertThatThrownBy(() -> cut.get(10, TimeUnit.SECONDS))
                    .as("the write was sent, so its outcome is unknown")
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .hasMessage("unknown");
            assertThatThrownBy(() -> hold(closing, "late", "", journal, true))
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("was closed before");
            Files.createFile(gate);
            assertThat(whole.get(60, TimeUnit.SECONDS)).containsEntry("tag", "whole");
            assertThat(pids(journal)).hasSize(1);
        }
    }

    // Harm: a caller cancelled while its line connects ends the process under every other line.
    @Test
    void anInterruptedCallerLeavesTheProcessToTheOtherLines() throws Exception {
        install("alpha", "token", "1");
        final Path journal = directory.resolve("journal");
        final Path gate = directory.resolve("gate");
        try (Ledger ledger = new Ledger(null, catalog(), directory.resolve("s.sock"));
                InstalledService.Line one = ledger.open();
                InstalledService.Line two = ledger.open()) {
            final FutureTask<Map<String, Object>> held =
                    asking(() -> hold(one, "held", gate.toString(), journal, true));
            awaitJournal(journal, "received held");
            final FutureTask<Map<String, Object>> cancelled =
                    asking(
                            () -> {
                                Thread.currentThread().interrupt();
                                return hold(two, "cancelled", "", journal, true);
                            });

            assertThatThrownBy(() -> cancelled.get(60, TimeUnit.SECONDS))
                    .as("the write was never sent")
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOf(BuildReaderException.class);
            Files.createFile(gate);
            assertThat(held.get(60, TimeUnit.SECONDS)).containsEntry("tag", "held");
            assertThat(pids(journal)).hasSize(1);
        }
    }

    private static <T> FutureTask<T> asking(final java.util.concurrent.Callable<T> question) {
        final FutureTask<T> task = new FutureTask<>(question);
        Thread.ofVirtual().start(task);
        return task;
    }

    private static Map<String, Object> hold(
            final InstalledService.Line line,
            final String tag,
            final String gate,
            final Path journal,
            final boolean write) {
        return callOnce(line::asked, Operation.HOLD, Ledger.held(tag, gate, journal), null, write);
    }

    private static List<Map<String, Object>> count(
            final InstalledService.Line line,
            final long pause,
            final int replies,
            final Duration eachReply,
            final @Nullable Duration total,
            final int mostReplies) {
        return callMore(
                line::asked,
                Operation.COUNT,
                Map.of("api", API, "pause", pause, "replies", replies),
                null,
                false,
                eachReply,
                total,
                mostReplies);
    }

    /** The journal's lines without the process id that heads each. */
    private static List<String> journal(final Path journal) throws IOException {
        if (!Files.exists(journal)) {
            return List.of();
        }
        return Files.readAllLines(journal).stream()
                .map(line -> line.substring(line.indexOf(' ') + 1))
                .toList();
    }

    /** The distinct process ids that wrote to the journal. */
    private static Set<String> pids(final Path journal) throws IOException {
        return Files.readAllLines(journal).stream()
                .map(line -> line.substring(0, line.indexOf(' ')))
                .collect(Collectors.toSet());
    }

    private static void awaitJournal(final Path journal, final String line) throws Exception {
        final long until = System.nanoTime() + 30_000_000_000L;
        while (!journal(journal).contains(line)) {
            if (System.nanoTime() > until) {
                throw new AssertionError("the adapter never wrote '" + line + "'");
            }
            Thread.sleep(20);
        }
    }

    /** Waits until a caller is parked or done, so that its call has begun. */
    private static void awaitWaiting(final Thread caller) throws InterruptedException {
        final long until = System.nanoTime() + 10_000_000_000L;
        while (caller.getState() != Thread.State.WAITING
                && caller.getState() != Thread.State.TERMINATED
                && System.nanoTime() < until) {
            Thread.sleep(20);
        }
    }

    private long burstLines() {
        return logged().stream().filter(each -> each.endsWith(": xxxburst")).count();
    }

    private long droppedLines() {
        long dropped = 0;
        for (final String each : logged()) {
            final Matcher matcher = DROPPED.matcher(each);
            if (matcher.find()) {
                dropped += Long.parseLong(matcher.group(1));
            }
        }
        return dropped;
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
                        Modifier.isProtected(
                                InstalledService.class.getDeclaredMethod("line").getModifiers()))
                .as("a subclass opens the lines")
                .isTrue();
        for (final java.lang.reflect.Constructor<?> constructor :
                List.of(
                        InstalledService.class.getDeclaredConstructor(
                                String.class,
                                String.class,
                                AdapterDirectory.class,
                                Path.class,
                                LimitFactors.class),
                        InstalledService.class.getDeclaredConstructor(
                                String.class, String.class, LimitFactors.class))) {
            assertThat(Modifier.isProtected(constructor.getModifiers()))
                    .as("a service of another repository starts with %s", constructor)
                    .isTrue();
        }
        assertThat(Modifier.isPublic(InstalledService.Line.class.getModifiers())).isTrue();
        assertThat(
                        InstalledService.Line.class.getMethod(
                                "asked",
                                String.class,
                                boolean.class,
                                InstalledService.Question.class))
                .as("another repository puts its own generated client on a line")
                .isNotNull();
        assertThat(Modifier.isPublic(InstalledService.Question.class.getModifiers())).isTrue();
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
                        + "\"version\":\"1.0\",\"functions\":[\"mailbox\",\"inbound\"],\"credentialKinds\":[]}]}\n"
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
        Launcher.write(
                home.resolve(AdapterDirectory.EXECUTABLE),
                Map.of(
                        FakeLedgerAdapter.NAME,
                        name,
                        FakeLedgerAdapter.KINDS,
                        kinds,
                        FakeLedgerAdapter.VERSION,
                        version),
                FakeLedgerAdapter.class);
    }
}
