package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.credential.Credential;
import org.junit.jupiter.api.Test;

/** Tests how a credential's record and secret go on a request to a package repository. */
class VaultRepositoriesCommandTest {

    private static Credential record(
            final String kind, final String login, final Map<String, String> parameters) {
        return new Credential(
                "corp",
                Credential.Instance.at("packages", "https://nexus.corp.example/"),
                null,
                NeedCredentials.PERSON,
                login == null ? null : new Credential.Account(null, login),
                kind,
                parameters,
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    @Test
    void aBasicCredentialIsSentEncodedAndKeptOutOfAnswersInEachForm() {
        final String encoded =
                Base64.getEncoder()
                        .encodeToString("builder:a-long-password".getBytes(StandardCharsets.UTF_8));

        final VaultRepositoriesCommand.Presented presented =
                VaultRepositoriesCommand.presented(
                        record("basic", "builder", Map.of()), "a-long-password");

        assertThat(presented.refusal()).isNull();
        assertThat(presented.header()).isEqualTo("Authorization");
        assertThat(presented.value())
                .as("the record's login and the password alone, which is the secret")
                .isEqualTo("Basic " + encoded);
        assertThat(presented.secrets())
                .containsExactlyInAnyOrder("builder:a-long-password", encoded, "a-long-password");
        assertThat(presented.toString()).doesNotContain("password", encoded);
    }

    @Test
    void aBasicPasswordTooShortToKeepOutOfAnswersIsRefusedWithoutItsValue() {
        final VaultRepositoriesCommand.Presented refused =
                VaultRepositoriesCommand.presented(
                        record("basic", "builder", Map.of()), "shortpw0123");
        final VaultRepositoriesCommand.Presented served =
                VaultRepositoriesCommand.presented(
                        record("basic", "builder", Map.of()), "twelve-chars");

        assertThat(refused.refusal())
                .isNotNull()
                .contains("12 characters")
                .contains("kept out of answers")
                .doesNotContain("shortpw0123");
        assertThat(served.refusal()).isNull();
        assertThat(served.secrets()).contains("twelve-chars");
    }

    @Test
    void aBearerAndAHeaderCredentialGoWhereTheirKindSays() {
        assertThat(
                        VaultRepositoriesCommand.presented(
                                record("bearer", null, Map.of()), "t0ken-value"))
                .satisfies(
                        presented -> {
                            assertThat(presented.header()).isEqualTo("Authorization");
                            assertThat(presented.value()).isEqualTo("Bearer t0ken-value");
                        });
        assertThat(
                        VaultRepositoriesCommand.presented(
                                record("header", null, Map.of("header", "X-JFrog-Art-Api")),
                                "api-key-value"))
                .satisfies(
                        presented -> {
                            assertThat(presented.header()).isEqualTo("X-JFrog-Art-Api");
                            assertThat(presented.value()).isEqualTo("api-key-value");
                        });
    }

    @Test
    void aCredentialThatIsNoRepositoryCredentialIsRefusedWithoutItsValue() {
        assertThat(
                        VaultRepositoriesCommand.presented(
                                        record("basic", "a:b", Map.of()), "a-long-password-0123")
                                .refusal())
                .contains("login without a ':'")
                .doesNotContain("a-long-password-0123");
        assertThat(
                        VaultRepositoriesCommand.presented(
                                        record("header", null, Map.of("header", "a b")), "v")
                                .refusal())
                .contains("names no header");
        assertThat(
                        VaultRepositoriesCommand.presented(
                                        record("token", null, Map.of()), "sk-key")
                                .refusal())
                .contains("basic, bearer or header")
                .doesNotContain("sk-key");
        assertThat(
                        VaultRepositoriesCommand.presented(
                                        record("bearer", null, Map.of()), "with\nnewline")
                                .refusal())
                .contains("no value a header can carry")
                .doesNotContain("newline");
    }

    private int run(final java.nio.file.Path dir, final String... repository) {
        final org.fuin.porelo.core.config.XdgPaths xdg =
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                        new org.fuin.porelo.testing.FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        final var line = PoreloCli.commandLine(context);
        line.setOut(new java.io.PrintWriter(new java.io.StringWriter(), true));
        line.setErr(new java.io.PrintWriter(errors, true));
        final java.util.List<String> arguments =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                "vault",
                                "repositories",
                                "--port",
                                "0",
                                "--token-file",
                                dir.resolve("broker.token").toString(),
                                "--pid-file",
                                dir.resolve("broker.pid").toString()));
        for (final String each : repository) {
            arguments.add("--repository");
            arguments.add(each);
        }
        return line.execute(arguments.toArray(String[]::new));
    }

    private final java.io.StringWriter errors = new java.io.StringWriter();

    @Test
    void aCredentialIdOrPrefixThatDoesNotFitIsRefusedBeforeAnythingIsServed(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        assertThat(run(dir, "corp=Not_An_Id|https://nexus.corp.example/m/"))
                .as("an id that is no credential id, such as a vault entry's name")
                .isEqualTo(2);
        assertThat(errors.toString()).contains("is no repository name with a credential id");
        assertThat(dir.resolve("broker.token")).as("no token without a broker").doesNotExist();

        errors.getBuffer().setLength(0);
        assertThat(run(dir, "corp=repository/corp|https://nexus.corp.example/m/")).isEqualTo(2);

        errors.getBuffer().setLength(0);
        assertThat(run(dir, "corp=ghost|https://nexus.corp.example/m/"))
                .as("an id nothing records")
                .isEqualTo(2);
        assertThat(errors.toString())
                .contains("the credential 'ghost' does not read the repository corp");
    }

    @Test
    void aHeaderAFramingUsesOrAHeaderNoRequestCarriesIsNoRepositoryCredential() {
        for (final String header :
                new String[] {"Host", "content-length", "Transfer-Encoding", "CONNECTION", "a b"}) {
            assertThat(
                            VaultRepositoriesCommand.presented(
                                            record("header", null, Map.of("header", header)),
                                            "api-key-value-0123")
                                    .refusal())
                    .as("the header %s", header)
                    .isNotNull()
                    .doesNotContain("api-key-value-0123");
        }
    }
}
