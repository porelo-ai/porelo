package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a sign-in's answer may carry, and nothing else. */
class SignInGrantTest {

    private static Map<String, Object> answer() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", "device");
        map.put("authorizationUrl", "https://forge.example/login/device/code");
        map.put("tokenUrl", "https://forge.example/login/token");
        map.put("clientId", "public-client");
        map.put("scopes", "repo read:user");
        return map;
    }

    @Test
    void aGrantIsWrittenAndReadBackAsTheContractCarriesIt() {
        final SignInGrant grant = SignInGrant.of(answer());

        assertThat(grant.kind()).as("kind").isEqualTo(SignInGrant.Kind.DEVICE);
        assertThat(grant.clientId()).as("client").isEqualTo("public-client");
        assertThat(SignInGrant.of(grant.asMap())).as("round trip").isEqualTo(grant);
    }

    @Test
    void aGrantWithoutAClientIdIsAnswerableAndSaysSo() {
        final Map<String, Object> none = answer();
        none.remove("clientId");

        assertThat(SignInGrant.of(none).clientId()).as("no client id").isNull();
        assertThat(SignInGrant.of(none).asMap())
                .as("not on the wire")
                .doesNotContainKey("clientId");
    }

    @Test
    void anAddressThatIsNoHttpAddressIsRefused() {
        final Map<String, Object> file = answer();
        file.put("tokenUrl", "file:///etc/passwd");

        assertThatThrownBy(() -> SignInGrant.of(file))
                .as("a token address of another scheme")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokenUrl");
    }

    @Test
    void aKindThatIsNeitherDeviceNorBrowserIsRefused() {
        final Map<String, Object> other = answer();
        other.put("kind", "password");

        assertThatThrownBy(() -> SignInGrant.of(other))
                .as("a grant of a kind Porelo does not run")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("device or browser");
    }

    @Test
    void aClientIdOrScopesWithAControlCharacterAreRefused() {
        final Map<String, Object> client = answer();
        client.put("clientId", "client\nid");
        final Map<String, Object> scopes = answer();
        scopes.put("scopes", "repo\u0007");

        assertThatThrownBy(() -> SignInGrant.of(client))
                .as("client id")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignInGrant.of(scopes))
                .as("scopes")
                .isInstanceOf(IllegalArgumentException.class);
    }
}
