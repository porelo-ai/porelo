package org.fuin.porelo.core.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** A need is answered from the credentials of its instance, by what it states. */
class CredentialAnswerTest {

    private static final Set<String> REVIEW = Set.of("token", "basic");

    private static Credential.Holder person() {
        return new Credential.Holder("PERSON", null);
    }

    private static Credential credential(
            String id,
            String address,
            @Nullable String path,
            Credential.@Nullable Scope exception,
            Credential.Holder holder,
            @Nullable String login,
            String kind) {
        return new Credential(
                id,
                new Credential.Instance("demo", address, path),
                exception,
                holder,
                login == null ? null : new Credential.Account(null, login),
                kind,
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                true);
    }

    private static Credential whole(String id, String address) {
        return credential(id, address, null, null, person(), "ann", "token");
    }

    private static CredentialNeed need(
            String address, @Nullable String path, @Nullable String function) {
        return new CredentialNeed(
                new Credential.Instance("demo", address, path),
                "review",
                function,
                person(),
                null,
                null);
    }

    private static CredentialRegistry registry(Credential... all) {
        return new CredentialRegistry(List.of(all));
    }

    @Test
    void noCredentialIsRefusedNamingTheNeed() {
        assertThatThrownBy(
                        () ->
                                registry(whole("other", "https://b.example/"))
                                        .answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(NoCredential.class)
                .hasMessageContaining("review: read")
                .hasMessageContaining("https://a.example/")
                .hasMessageContaining("person");
    }

    @Test
    void twoEquallyNarrowAreRefusedNamingBoth() {
        final var two =
                registry(
                        whole("first", "https://a.example/"),
                        credential(
                                "second",
                                "https://a.example/",
                                null,
                                null,
                                person(),
                                "bob",
                                "token"));
        assertThatThrownBy(() -> two.answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(CredentialsCollide.class)
                .hasMessageContaining("'first'")
                .hasMessageContaining("'second'")
                .hasMessageContaining("review: read");
    }

    @Test
    void anExceptionNamingTheFunctionBeatsTheWholeInstance() {
        final var exception =
                credential(
                        "writer",
                        "https://a.example/",
                        null,
                        new Credential.Scope("review", List.of("comment")),
                        person(),
                        "ann",
                        "token");
        final var all = registry(whole("all", "https://a.example/"), exception);
        assertThat(all.answer(need("https://a.example/", null, "comment"), REVIEW).id())
                .isEqualTo("writer");
        assertThat(all.answer(need("https://a.example/", null, "read"), REVIEW).id())
                .isEqualTo("all");
    }

    @Test
    void aNeedNamingNoFunctionTakesOnlyACredentialForTheWholeService() {
        final var exception =
                credential(
                        "writer",
                        "https://a.example/",
                        null,
                        new Credential.Scope("review", List.of("comment")),
                        person(),
                        "ann",
                        "token");
        assertThatThrownBy(
                        () ->
                                registry(exception)
                                        .answer(need("https://a.example/", null, null), REVIEW))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aLongerPathBeatsAShorterOne() {
        final var group =
                credential("group", "https://a.example/", "acme", null, person(), "ann", "token");
        final var all = registry(whole("all", "https://a.example/"), group);
        assertThat(all.answer(need("https://a.example/", "acme/repo.git", null), REVIEW).id())
                .isEqualTo("group");
        assertThat(all.answer(need("https://a.example/", "acme-else/repo.git", null), REVIEW).id())
                .isEqualTo("all");
    }

    @Test
    void aCredentialOfAnotherHolderOrAccountIsNoCandidate() {
        final var task =
                credential(
                        "task",
                        "https://a.example/",
                        null,
                        null,
                        new Credential.Holder("TASK", "one"),
                        "ann",
                        "token");
        assertThatThrownBy(
                        () ->
                                registry(task)
                                        .answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(NoCredential.class);
        final var asked =
                new CredentialNeed(
                        new Credential.Instance("demo", "https://a.example/", null),
                        "review",
                        "read",
                        person(),
                        "bob",
                        null);
        assertThatThrownBy(() -> registry(whole("ann", "https://a.example/")).answer(asked, REVIEW))
                .isInstanceOf(NoCredential.class)
                .hasMessageContaining("as bob");
    }

    @Test
    void anSshKeyNeverAnswersReview() {
        final var key =
                credential("key", "https://a.example/", null, null, person(), null, "ssh-key");
        assertThatThrownBy(
                        () ->
                                registry(key)
                                        .answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void twoKindsWithNoKindStatedAreRefusedNamingBoth() {
        final var basic =
                credential("login", "https://a.example/", null, null, person(), "ann", "basic");
        assertThatThrownBy(
                        () ->
                                registry(whole("tok", "https://a.example/"), basic)
                                        .answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(CredentialKindUnsaid.class)
                .hasMessageContaining("token")
                .hasMessageContaining("basic");
    }

    @Test
    void aHostOnlyAnotherInstanceHasIsNoInstance() {
        assertThatThrownBy(
                        () ->
                                registry(whole("all", "https://a.example/"))
                                        .answer(
                                                need("https://other.example/", null, "read"),
                                                REVIEW))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void anExceptionForFetchNeverAnswersAPush() {
        final var fetch =
                credential(
                        "fetcher",
                        "https://a.example/",
                        null,
                        new Credential.Scope("git", List.of("fetch")),
                        person(),
                        "ann",
                        "token");
        final Set<String> kinds = Set.of("token");
        final Credential.Instance at = new Credential.Instance("demo", "https://a.example/", null);
        final var all = registry(fetch);
        assertThat(
                        all.answer(
                                        new CredentialNeed(
                                                at, "git", "fetch", person(), null, null),
                                        kinds)
                                .id())
                .isEqualTo("fetcher");
        assertThatThrownBy(
                        () ->
                                all.answer(
                                        new CredentialNeed(at, "git", "push", person(), null, null),
                                        kinds))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aCredentialWithNoPortStandsForItsHostOnAnyPortAndTheExactPortWins() {
        final var plain = whole("plain", "https://a.example/");
        final var exact = whole("exact", "https://a.example:8443/");
        final var all = registry(plain, exact);
        assertThat(all.answer(need("https://a.example:8443/", null, "read"), REVIEW).id())
                .isEqualTo("exact");
        assertThat(all.answer(need("https://a.example:9443/", null, "read"), REVIEW).id())
                .isEqualTo("plain");
        assertThat(all.answer(need("https://a.example:443/", null, "read"), REVIEW).id())
                .isEqualTo("plain");
        assertThatThrownBy(
                        () ->
                                registry(exact)
                                        .answer(need("https://a.example/", null, "read"), REVIEW))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aPlainHttpCredentialWithNoPortStandsForNoPortedAddress() {
        final var portless = whole("portless", "http://127.0.0.1/");
        final var exact = whole("exact", "http://127.0.0.1:3000/");
        assertThatThrownBy(
                        () ->
                                registry(portless)
                                        .answer(
                                                need("http://127.0.0.1:3000/", null, "read"),
                                                REVIEW))
                .as("a loopback port anybody on the machine may listen on")
                .isInstanceOf(NoCredential.class);
        assertThat(
                        registry(portless, exact)
                                .answer(need("http://127.0.0.1:3000/", null, "read"), REVIEW)
                                .id())
                .as("the credential of the port asked")
                .isEqualTo("exact");
    }
}
