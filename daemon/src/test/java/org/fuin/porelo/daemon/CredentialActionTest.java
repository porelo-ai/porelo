package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.core.credential.Credential;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The command that stores a credential names the file a person supplied, never the secret. */
class CredentialActionTest {
    @ParameterizedTest
    @CsvSource({"ssh-key,ssh://forge.example.org/", "token,https://forge.example.org/"})
    void aSuppliedFileIsNamedInTheStoreCommandAndNoSecretIs(String kind, String address) {
        final Credential credential =
                new Credential(
                        "forge",
                        Credential.Instance.at("git", address),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        kind,
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);

        assertThat(CredentialDeclarations.storeCommandFor(credential, "/example/credential"))
                .as("the supplied file must not become an interactive request for the value")
                .contains("--from-file /example/credential")
                .startsWith("porelo credentials declare --id forge");
        assertThat(CredentialDeclarations.storeCommandFor(credential))
                .as("without a file the secret is piped in on standard input")
                .doesNotContain("--from-file");
    }
}
