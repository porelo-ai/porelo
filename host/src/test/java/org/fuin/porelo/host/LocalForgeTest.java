package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LocalForgeTest {
    static final String SECRET = "fixture-admin-credential";
    final List<String> seen = new CopyOnWriteArrayList<>();
    final Map<String, Reply> replies = new ConcurrentHashMap<>();

    record Reply(int status, String body) {}

    LocalForge client(char[] token) {
        return TestForgeAdmin.create(
                token,
                (method, path, authorization, body) -> {
                    seen.add("/api/v1" + path);
                    assertThat(new String(authorization, StandardCharsets.US_ASCII))
                            .as("only the intended forge receives its credential")
                            .isEqualTo("token " + SECRET);
                    final Reply reply =
                            replies.getOrDefault("/api/v1" + path, new Reply(500, SECRET));
                    return new TestForgeAdmin.Response(
                            reply.status(), reply.body().getBytes(StandardCharsets.UTF_8));
                });
    }

    LocalForge api() {
        return client(SECRET.toCharArray());
    }

    @Test
    void aRedirectIsRefusedWithoutSendingTheTokenAgain() {
        replies.put("/api/v1/orgs/alpha", new Reply(302, SECRET));
        try (var api = api()) {
            assertThatThrownBy(() -> api.request("GET", "/orgs/alpha", null, 200, 404))
                    .as("redirects cannot move an administrator credential")
                    .isInstanceOf(LocalForge.Refusal.class)
                    .hasMessageContaining("HTTP 302")
                    .hasMessageNotContaining(SECRET);
        }
        assertThat(seen)
                .as("only the original request was sent")
                .containsExactly("/api/v1/orgs/alpha");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 500, 503})
    void refusalCodesDistinguishDataFromUnavailableDependencies(int status) {
        replies.put("/api/v1/test", new Reply(status, SECRET));
        try (var api = api()) {
            assertThatThrownBy(() -> api.request("GET", "/test", null, 200))
                    .as("response body and credential remain secret")
                    .isInstanceOfSatisfying(
                            LocalForge.Refusal.class,
                            error ->
                                    assertThat(error.exitCode())
                                            .as("server faults are unavailable dependencies")
                                            .isEqualTo(status >= 500 ? 69 : 65))
                    .hasMessageNotContaining(SECRET);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "not JSON", "", "{broken"})
    void anAmbiguousSuccessNeverMeansAnIdentityIsAbsent(String body) {
        replies.put("/api/v1/test", new Reply(200, body));
        try (var api = api()) {
            assertThatThrownBy(() -> api.request("GET", "/test", null, 200, 404))
                    .as("only 404 proves absence")
                    .isInstanceOf(LocalForge.Refusal.class);
        }
    }

    @Test
    void aMissingIdentityAndAnEmptyMutationHaveTheirOwnMeaning() {
        replies.put("/api/v1/missing", new Reply(404, ""));
        replies.put("/api/v1/deleted", new Reply(204, ""));
        try (var api = api()) {
            assertThat(api.request("GET", "/missing", null, 200, 404))
                    .as("404 is an explicit absence")
                    .isNull();
            assertThat(api.request("DELETE", "/deleted", null, 204))
                    .as("successful deletion may carry no JSON")
                    .isNull();
        }
    }

    @Test
    void everyPageIsReadUntilAnEmptyOne() {
        replies.put("/api/v1/list?limit=50&page=1", new Reply(200, "[{\"id\":1}]"));
        replies.put("/api/v1/list?limit=50&page=2", new Reply(200, "[{\"id\":2}]"));
        replies.put("/api/v1/list?limit=50&page=3", new Reply(200, "[]"));
        try (var api = api()) {
            assertThat(api.listing("/list")).as("later pages cannot hide identities").hasSize(2);
        }
        assertThat(seen).as("the empty page completes the listing").hasSize(3);
    }

    @Test
    void aRepeatedPageWithReorderedFieldsIsRefused() {
        replies.put(
                "/api/v1/list?limit=50&page=1", new Reply(200, "[{\"id\":1,\"name\":\"one\"}]"));
        replies.put(
                "/api/v1/list?limit=50&page=2", new Reply(200, "[{\"name\":\"one\",\"id\":1}]"));
        try (var api = api()) {
            assertThatThrownBy(() -> api.listing("/list"))
                    .as("map order cannot hide a repeated page")
                    .hasMessageContaining("repeated a page");
        }
    }

    @Test
    void aBodyOverOneMegabyteIsRefused() {
        replies.put("/api/v1/test", new Reply(200, "x".repeat(1024 * 1024 + 1)));
        try (var api = api()) {
            assertThatThrownBy(() -> api.request("GET", "/test", null, 200))
                    .as("an unbounded reply cannot exhaust the host")
                    .isInstanceOf(LocalForge.Refusal.class);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "//elsewhere/test",
                "/test\r\nInjected: yes",
                "https://elsewhere/test",
                "/test#fragment"
            })
    void anApiRouteCannotChooseAnotherOriginOrInjectHeaders(String path) {
        try (var api = api()) {
            assertThatThrownBy(() -> api.request("GET", path, null, 200))
                    .as("the caller supplies a relative API route")
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(seen).as("invalid routes cause no request").isEmpty();
    }

    @Test
    void closingTheClientClearsItsOwnedTokenWithoutChangingTheCallersBuffer() {
        final char[] token = SECRET.toCharArray();
        final var api = client(token);
        api.close();
        assertThat(token)
                .as("the caller retains responsibility for its own buffer")
                .containsExactly(SECRET.toCharArray());
        assertThat(api.toString())
                .as("debug output never reveals credentials")
                .doesNotContain(SECRET);
    }
}
