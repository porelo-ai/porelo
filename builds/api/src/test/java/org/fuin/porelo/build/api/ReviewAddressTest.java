package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The one rule for a review address's origin: https, or plain http on this machine's forge. */
class ReviewAddressTest {

    @ParameterizedTest
    @CsvSource({
        "https://forge.example/o/r, https://forge.example",
        "https://forge.example:8443/o/r/pull/1, https://forge.example:8443",
        "http://127.0.0.1:3000/o/r, http://127.0.0.1:3000",
        "http://127.0.0.1:1, http://127.0.0.1:1",
        "http://127.0.0.1:65535/o, http://127.0.0.1:65535"
    })
    void anHttpsOrLoopbackAddressHasItsOrigin(final String address, final String origin) {
        assertThat(ReviewAddress.origin(address)).as(address).isEqualTo(origin);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1/o/r",
                "http://127.0.0.1:0/o/r",
                "http://127.0.0.1:03000/o/r",
                "http://127.0.0.1:65536/o/r",
                "http://127.0.0.1:99999/o/r",
                "http://localhost:3000/o/r",
                "http://[::1]:3000/o/r",
                "http://127.0.0.2:3000/o/r",
                "http://127.0.0.1.example:3000/o/r",
                "http://forge.example:3000/o/r",
                "http://user@127.0.0.1:3000/o/r",
                "http://127.0.0.1:3000@forge.example/o/r",
                "http://127.0.0.1:3000/o/r?x=1",
                "http://127.0.0.1:3000/o/r#x",
                "HTTP://127.0.0.1:3000/o/r",
                "ssh://git@forge.example/o/r",
                "git@forge.example:o/r",
                ""
            })
    void anyOtherAddressHasNone(final String address) {
        assertThat(ReviewAddress.origin(address)).as(address).isNull();
        assertThat(ReviewAddress.isLoopback(address)).as(address).isFalse();
    }

    @Test
    void aRepositoryAndAPullRequestTakeTheLoopbackOriginWithProfileTwosSegments() {
        assertThat(ReviewAddress.isRepository("http://127.0.0.1:3000/o/r")).isTrue();
        assertThat(ReviewAddress.isRepository("http://127.0.0.1:3000/r")).isFalse();
        assertThat(ReviewAddress.isRepository("http://localhost:3000/o/r")).isFalse();
        assertThat(ReviewAddress.isPullRequest("http://127.0.0.1:3000/o/r/pulls/1")).isTrue();
        assertThat(ReviewAddress.isPullRequest("http://127.0.0.1:3000/o/r/pulls/x")).isFalse();
        assertThat(ReviewAddress.isPullRequest("https://forge.example/o/r/pull/1")).isTrue();
    }

    @Test
    void anAddressLiesAtTheLentInstanceOnlyAtItsSchemeAndPort() {
        final String loopback = "http://127.0.0.1:3000/";
        assertThat(ReviewAddress.isAt("http://127.0.0.1:3000/o/r", loopback)).isTrue();
        assertThat(ReviewAddress.isAt("http://127.0.0.1:3001/o/r", loopback)).isFalse();
        assertThat(ReviewAddress.isAt("https://127.0.0.1:3000/o/r", loopback)).isFalse();
        assertThat(ReviewAddress.isAt("http://127.0.0.1:3000/o/r", "https://127.0.0.1:3000/"))
                .isFalse();
        assertThat(ReviewAddress.isAt("https://forge.example/o/r", "https://forge.example/"))
                .isTrue();
        assertThat(ReviewAddress.isAt("https://forge.example:8443/o/r", "https://forge.example/"))
                .isFalse();
        assertThat(ReviewAddress.isAt("https://forge.example/o/r", "http://forge.example/"))
                .isFalse();
        assertThat(ReviewAddress.isAt("https://forge.example/o/r", ""))
                .as("an instance with no origin binds nothing")
                .isFalse();
        assertThat(ReviewAddress.isAt("https://elsewhere.example/o/r", "https://forge.example/"))
                .as("another host")
                .isFalse();
        assertThat(ReviewAddress.isAt("https://FORGE.example:443/o/r", "https://forge.example/"))
                .as("the host in any case, the default port as none")
                .isTrue();
    }

    @Test
    void aTokenIsLentOverPlainHttpOnlyAtTheLoopbackOrigin() {
        assertThat(ReviewAddress.isLendable("http://127.0.0.1:3000/")).isTrue();
        assertThat(ReviewAddress.isLendable("https://forge.example/")).isTrue();
        assertThat(ReviewAddress.isLendable("")).isTrue();
        assertThat(ReviewAddress.isLendable("http://127.0.0.1/")).isFalse();
        assertThat(ReviewAddress.isLendable("http://localhost:3000/")).isFalse();
        assertThat(ReviewAddress.isLendable("HTTP://forge.example/")).isFalse();
        assertThat(ReviewAddress.isLendable("ssh://git@forge.example/")).as("ssh").isFalse();
        assertThat(ReviewAddress.isSecure("HTTPS://forge.example/o/r.git")).isTrue();
        assertThat(ReviewAddress.isSecure("http://127.0.0.1:3000/o/r.git")).isFalse();
        assertThat(ReviewAddress.isSecure("git@forge.example:o/r.git")).isFalse();
        assertThat(ReviewAddress.isLendable("forge.example")).as("no scheme").isFalse();
        assertThat(ReviewAddress.isLendable("HTTPS://forge.example/"))
                .as("a scheme the rule does not write")
                .isFalse();
    }

    @Test
    void aPlaceNameInEitherWebSchemeInAnyCaseNamesAPullRequest() {
        assertThat(ReviewAddress.isWeb("https://forge.example/o/r/pull/1")).isTrue();
        assertThat(ReviewAddress.isWeb("HTTP://127.0.0.1:3000/o/r/pulls/1")).isTrue();
        assertThat(ReviewAddress.isWeb("shop/app/shop-2")).isFalse();
    }

    @Test
    void theProfileSchemaCarriesTheLoopbackOriginAsTheRuleStatesIt() throws IOException {
        final Map<?, ?> schema;
        try (InputStream in =
                ReviewAddressTest.class.getResourceAsStream(
                        "/porelo-contracts/json-schema/review/review-profile-2.schema.json")) {
            schema =
                    (Map<?, ?>)
                            Json.parse(
                                    new String(
                                            Objects.requireNonNull(in, "the schema").readAllBytes(),
                                            StandardCharsets.UTF_8));
        }
        final Map<?, ?> forgeUrl = (Map<?, ?>) ((Map<?, ?>) schema.get("$defs")).get("forgeUrl");
        assertThat(String.valueOf(forgeUrl.get("pattern")))
                .as("the schema's forge address: https, or this rule's one plain http origin")
                .startsWith("^(https://")
                .contains("|" + ReviewAddress.LOOPBACK_ORIGIN + ")");
    }

    @ParameterizedTest
    @CsvSource({
        "https://forge.example/acme/repo/pull/7,            https://forge.example/acme/repo",
        "https://forge.example/acme/repo/-/changes/7/files, https://forge.example/acme/repo",
        "https://FORGE.example/Acme/Repo/items/7,           https://forge.example/acme/repo",
        "HTTPS://forge.example/acme/repo/items/7,           https://forge.example/acme/repo",
        "https://forge.example/acme/repo/pull/7,            https://forge.example:443/acme/repo",
        "https://forge.example:443/acme/repo/pull/7,        https://forge.example/acme/repo",
        "https://forge.example:8443/acme/repo/pull/7,       https://forge.example:8443/acme/repo",
        "http://127.0.0.1:3000/acme/repo/pulls/7,           http://127.0.0.1:3000/acme/repo"
    })
    void anAddressBelowTheRepositoryIsItsPullRequestsHoweverTheForgeWritesIt(
            final String address, final String repository) {
        assertThat(ReviewAddress.isPullRequestOf(address, repository, "marker")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/acme/repo/../../victim/repo/pulls/7",
                "https://forge.example/acme/repo/./pulls/7",
                "https://forge.example/acme/repo/..",
                "https://forge.example/acme/repo//pulls/7",
                "https://forge.example/acme/repo/",
                "https://forge.example/acme/repo/%2e%2e/%2e%2e/victim/repo/pulls/7",
                "https://forge.example/acme/repo/..%2f..%2fvictim/repo/pulls/7",
                "https://forge.example/acme/repo/pulls%2F7",
                "https://forge.example/acme/repo\\..\\victim/pulls/7",
                "https://forge.example/acme/repo",
                "https://forge.example/acme/repox/pulls/7",
                "https://forge.example/victim/repo/pulls/7",
                "https://other.example/acme/repo/pulls/7",
                "https://forge.example:8443/acme/repo/pulls/7",
                "http://forge.example/acme/repo/pulls/7",
                "https://user@forge.example/acme/repo/pulls/7",
                "https://forge.example@other.example/acme/repo/pulls/7",
                "https://forge.example/acme/repo/pulls/7?page=1",
                "https://forge.example/acme/repo/pulls/7#top",
                "https://forge.example/acme/repo/pulls/marker",
                "https://forge.example/acme/repo/pulls/7 ",
                "https://forge.example/acme/repo/pulls/7\n",
                "https://forge.example/ac\u212ae/repo/pulls/7"
            })
    void anAddressThatIsNotBelowTheRepositoryIsNotItsPullRequests(final String address) {
        // Harm: a person is sent to, or a call goes out for, another repository's pull request.
        assertThat(
                        ReviewAddress.isPullRequestOf(
                                address, "https://forge.example/acme/repo", "marker"))
                .isFalse();
    }

    @Test
    void theForgeOnThisMachineIsComparedByItsExactPort() {
        final String repository = "http://127.0.0.1:3000/acme/repo";

        assertThat(
                        ReviewAddress.isPullRequestOf(
                                "http://127.0.0.1:3001/acme/repo/pulls/7", repository, "marker"))
                .isFalse();
        assertThat(
                        ReviewAddress.isPullRequestOf(
                                "http://localhost:3000/acme/repo/pulls/7", repository, "marker"))
                .isFalse();
        assertThat(
                        ReviewAddress.isPullRequestOf(
                                "https://127.0.0.1:3000/acme/repo/pulls/7", repository, "marker"))
                .isFalse();
    }
}
