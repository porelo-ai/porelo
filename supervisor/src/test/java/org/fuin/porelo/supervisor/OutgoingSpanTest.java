package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.telemetry.AttributeKeys;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.telemetry.TelemetryInMemory.Kind;
import org.fuin.porelo.vault.oauth.OAuthHttp;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What of an outgoing call an exporter is given, through the telemetry itself. Harm: what a
 * collector holds is read by whoever runs it, so nothing a task wrote and no key may be in it.
 */
class OutgoingSpanTest {

    /** What a call to another host may say of itself; no sender adds a key of its own. */
    private static final Set<String> KEYS =
            Set.of(
                    "error.type",
                    "http.request.body.size",
                    "http.request.method",
                    "http.request.resend_count",
                    "http.response.body.size",
                    "http.response.status_code",
                    "porelo.http.held_seconds",
                    "porelo.http.queued_seconds",
                    "porelo.http.retry_after_seconds",
                    "porelo.http.tries",
                    "porelo.ratelimit.remaining",
                    "porelo.target",
                    "server.address",
                    "server.port",
                    "url.template");

    private static final Set<String> MEASURES =
            Set.of(
                    "http.client.request.body.size",
                    "http.client.request.duration",
                    "http.client.response.body.size");

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "service",
                    "1",
                    Map.of(),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    @AfterEach
    void close() {
        telemetry.close();
    }

    @Test
    void theKeysOfACallAreOnTheAgreedList() {
        assertThat(AttributeKeys.ALL).as("the agreed keys").containsAll(KEYS);
    }

    @Test
    void aSecretATaskWritesIntoItsRequestReachesNoExporter(@TempDir Path dir) throws Exception {
        try (Destination provider = Destination.tcp(Destination.json("{}"));
                VaultProxy proxy = vault(dir, provider.address())) {
            Destination.send(
                    proxy.port(),
                    "PLANTEDMETHOD /planted-segment?planted=marker-query HTTP/1.1\r\n"
                            + "X-Api-Key: planted-token\r\n"
                            + "Traceparent: 00-0123456789abcdef0123456789abcdef-0123456789abcdef-01\r\n"
                            + "Tracestate: planted=marker-value\r\n"
                            + "Content-Length: 14\r\n\r\n\"planted-body\"");

            final FinishedSpan span = only();
            assertThat(span.name()).as("the span's name").isEqualTo("_OTHER /{path}");
            assertThat(span.kind()).isEqualTo(Kind.CLIENT);
            assertThat(span.attributes())
                    .containsEntry("http.request.method", "_OTHER")
                    .containsEntry("porelo.target", "credential")
                    .containsEntry("url.template", "/{path}");
            assertThat(span.links()).as("the task's trace is not even linked").isEmpty();
            assertThat(provider.heads().getFirst().value("traceparent"))
                    .as("the gateway's own trace arrives, not the task's")
                    .contains(span.traceId(), span.spanId());
            holdsNothingOf("planted", "PLANTED", "marker", "the-real-key", "0123456789abcdef");
        }
    }

    @Test
    void aCallStandsUnderTheWorkThatMakesIt() throws Exception {
        try (Destination service =
                Destination.tcp(Destination.json("{\"access_token\":\"planted-access\"}"))) {
            final FinishedSpan work;
            try (Span outer = telemetry.span("command").start()) {
                new TokenPurchase(
                                new TokenPurchase.Client(
                                        service.address() + "/planted-segment?planted=marker",
                                        "client",
                                        "planted-secret",
                                        "",
                                        null),
                                new OAuthHttp(
                                        new Http(HttpClient.newHttpClient(), telemetry.observer()),
                                        "provider-a"),
                                Clock.systemUTC())
                        .current();
            }
            work = named("command");

            final FinishedSpan call = named("POST /token");
            assertThat(call.parentId()).as("the span above the call").isEqualTo(work.spanId());
            assertThat(call.traceId()).isEqualTo(work.traceId());
            assertThat(call.attributes()).containsEntry("porelo.target", "provider-a");
            holdsNothingOf("planted", "marker");
        }
    }

    private void holdsNothingOf(String... planted) {
        assertThat(telemetry.spans().toString()).as("the spans").doesNotContain(planted);
        assertThat(telemetry.measures().toString()).as("the measures").doesNotContain(planted);
        assertThat(telemetry.spans())
                .as("each span holds the keys of a call alone")
                .allSatisfy(span -> assertThat(KEYS).containsAll(span.attributes().keySet()));
        assertThat(telemetry.measures())
                .as("each measure is a call's, counted by the keys of a call alone")
                .isNotEmpty()
                .allSatisfy(
                        measure -> {
                            assertThat(MEASURES).contains(measure.name());
                            assertThat(KEYS).containsAll(measure.attributes().keySet());
                        });
    }

    private FinishedSpan named(String name) {
        return telemetry.spans().stream()
                .filter(span -> span.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no span " + name));
    }

    /** The one span, waited for: the answer reaches the task before the broker closes it. */
    private FinishedSpan only() throws InterruptedException {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        List<FinishedSpan> spans = telemetry.spans();
        while (spans.isEmpty()) {
            assertThat(System.nanoTime()).as("a span within 30 seconds").isLessThan(until);
            Thread.sleep(5);
            spans = telemetry.spans();
        }
        assertThat(spans).as("the spans").hasSize(1);
        return spans.getFirst();
    }

    private VaultProxy vault(Path dir, String upstream) {
        final VaultProxy proxy =
                new VaultProxy(
                        Destination.here(),
                        upstream,
                        presented -> new TokenExchange.Granted("the-real-key", "model"),
                        "x-api-key",
                        "",
                        null,
                        Map.of(),
                        Map.of(),
                        line -> {},
                        Path.of("/nonexistent/porelo-no-authorities"),
                        null,
                        LimitFactors.DEFAULT,
                        null,
                        telemetry.observer(),
                        McpSpans.NONE);
        Thread.ofPlatform().daemon().start(proxy);
        return proxy;
    }
}
