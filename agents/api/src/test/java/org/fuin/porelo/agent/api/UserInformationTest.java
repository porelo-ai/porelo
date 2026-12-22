package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link UserInformation}. Harm: a password or a token written into an address is kept
 * unencrypted and shown.
 */
class UserInformationTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://walnut:plumtree@host.example/",
                "http://walnut:plumtree@host.example",
                "https://walnut%3Aplumtree@host.example/x",
                "https://walnut@host.example/",
                "https://:plumtree@host.example",
                "https://walnut:plumtree@under_score/",
                "https://walnut:plum tree|x@host.example/",
                "https://walnut:plumtree@[::1]:8443/",
                "unix://walnut:plumtree@host.example/run/x.sock"
            })
    void isFoundBeforeAnAtSignInTheAuthority(final String address) {
        assertThat(UserInformation.in(address)).as(address).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://host.example",
                "https://host.example/@scope/package",
                "https://host.example?mail=walnut@host.example",
                "https://host.example#walnut@host.example",
                "https://[2001:db8::1]:8443/v1",
                "unix:///run/user/1000/porelo/mcp/task-1.sock",
                "unix:/run/user/1000/porelo/mcp/task-1.sock",
                "https://",
                ""
            })
    void isNotFoundInAPathAQueryAFragmentOrAHost(final String address) {
        assertThat(UserInformation.in(address)).as(address).isFalse();
    }

    @Test
    void endsWithTheAuthorityAtTheFirstSlash() {
        assertThat(UserInformation.in("https://walnut:plum/tree@host.example/"))
                .as("what follows the first slash is a path")
                .isFalse();
    }
}
