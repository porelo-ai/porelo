package org.fuin.porelo.core.credential;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link Credential#covers}: a credential is for its host and its path, and nothing that
 * only begins alike.
 */
class CredentialTest {

    private static Credential at(String match) {
        return new Credential(
                "forge",
                Credential.Instance.at("git", match),
                null,
                new Credential.Holder("PERSON", null),
                null,
                "token",
                java.util.Map.of(),
                java.util.Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    @Test
    void aMatchCoversItsHostAndWhatIsBelowItNotAHostOrPathThatOnlyBeginsLikeIt() {

        // A plain prefix: 'https://forge.example' covered 'https://forge.example.evil.example', and
        // '/org' '/org-evil'.
        assertThat(at("https://forge.example").covers("https://forge.example/org/repo")).isTrue();
        assertThat(at("https://forge.example").covers("https://forge.example")).isTrue();
        assertThat(at("https://forge.example").covers("https://forge.example.evil.example/x"))
                .isFalse();
        assertThat(at("https://forge.example/org").covers("https://forge.example/org/repo"))
                .isTrue();
        assertThat(at("https://forge.example/org").covers("https://forge.example/org-evil/repo"))
                .isFalse();
        assertThat(at("https://forge.example/org/").covers("https://forge.example/org/repo"))
                .isTrue();
    }

    @Test
    void aRecordForAnIpv6HostCoversItsScpSpellingAndNoOtherHost() {

        // Normalised at the first colon inside the brackets, 'git@[2001:db8::1]:x' read as
        // 'ssh://[2001/db8::1]:x', which no record for its host covers.
        final CredentialRegistry registry =
                new CredentialRegistry(List.of(at("ssh://[2001:db8::1]")));
        assertThat(CredentialRegistry.normalise("git@[2001:db8::1]:acme/demo.git"))
                .isEqualTo("ssh://[2001:db8::1]/acme/demo.git");
        assertThat(answered(registry, "git@[2001:db8::1]:acme/demo.git"))
                .as("the record for the host git connects to")
                .isNotNull();
        assertThat(answered(registry, "git@[2001:db8::2]:acme/demo.git"))
                .as("another IPv6 host")
                .isNull();
    }

    @Test
    void aUserIsStrippedOnlyInsideTheAuthority() {
        // Read up to the first '/', the '@' after a '#' made forge.example's record cover an
        // address
        // git takes to evil.example.
        assertThat(CredentialRegistry.normalise("https://evil.example#@forge.example/x"))
                .as("an https authority ends at '#'")
                .isEqualTo("https://evil.example#@forge.example/x");
        assertThat(CredentialRegistry.normalise("https://evil.example?@forge.example/x"))
                .as("an https authority ends at '?'")
                .isEqualTo("https://evil.example?@forge.example/x");
        assertThat(CredentialRegistry.normalise("https://me@forge.example/x"))
                .as("a user in the authority is no part of the destination")
                .isEqualTo("https://forge.example/x");
        assertThat(CredentialRegistry.normalise("ssh://evil.example#@forge.example/x"))
                .as("ssh takes the host after the last '@' before the first '/'")
                .isEqualTo("ssh://forge.example/x");
        assertThat(CredentialRegistry.normalise("ssh://git@forge.example/a/@other.example/b"))
                .as("an '@' in the path is no user")
                .isEqualTo("ssh://forge.example/a/@other.example/b");
        assertThat(
                        answered(
                                new CredentialRegistry(List.of(at("https://forge.example"))),
                                "https://evil.example#@forge.example/x"))
                .as("forge.example's record does not cover an address git takes to evil.example")
                .isNull();
    }

    private static Credential answered(CredentialRegistry registry, String url) {
        try {
            return registry.answer(
                    new CredentialNeed(
                            Credential.Instance.at("git", url),
                            "git",
                            null,
                            new Credential.Holder("PERSON", null),
                            null,
                            null),
                    java.util.Set.of("token"));
        } catch (CredentialException none) {
            return null;
        }
    }

    @Test
    void aScopeIsWrittenInOneOrderSoTheChecksumIsTheSameInEveryProcess() {
        assertThat(new Credential.Scope("git", List.of()).asMap().keySet())
                .as("a map of fixed contents iterates in another order in each process")
                .containsExactly("service", "functions");
    }
}
