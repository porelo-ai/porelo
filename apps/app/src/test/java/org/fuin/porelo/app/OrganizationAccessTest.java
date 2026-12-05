package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.OrganizationAccess;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Harm guarded: this person's forge token sent to a server it was not declared for. */
class OrganizationAccessTest {

    @TempDir private Path dir;

    /**
     * A port is another server than the one a forge's name stands for: a token declared for the
     * host alone must not go there, and nothing is found by a name the host implies.
     */
    @ParameterizedTest
    @CsvSource({
        "https://forge.example.org/acme/o.git, , ",
        "https://forge.example.org:9999/acme/o.git, , ",
        "https://forge.example.org:9999/acme/o.git, https://forge.example.org, ",
        "https://forge.example.org:9999/acme/o.git, https://forge.example.org:9999, tok-declared",
        "https://forge.example.org:9999/acme/o.git, https://forge.example.org:9999/acme/, tok-declared",
        "ssh://git@forge.example.org:2222/acme/o.git, , ",
        "git@forge.example.org:acme/o.git, , ",
    })
    void a_token_goes_to_an_address_with_a_port_only_when_declared_for_that_port(
            final String address, final String declared, final String expected) throws Exception {
        final Path file = dir.resolve("credentials.yml");
        Files.writeString(
                file,
                declared == null
                        ? "credentials: []\n"
                        : TestCredentials.yaml(declared, "token", "vault", "declared"));
        final CredentialRegistry registry = CredentialRegistry.read(file);

        assertThat(
                        OrganizationAccess.forgeToken(
                                found -> new VaultEntry("tok-declared", "token"),
                                url -> declaredFor(registry, url),
                                name -> null,
                                ForgeAddress.of(address)))
                .isEqualTo(expected);
    }

    /**
     * Harm guarded: git runs in a clean environment, so the helper found the variable empty, every
     * read and write answered that the organization could not be reached, and nobody was told why.
     */
    @org.junit.jupiter.api.Test
    void a_token_declared_in_a_variable_reaches_the_helper_git_starts() throws Exception {
        final Path binary = dir.resolve("porelo");
        Files.writeString(
                binary, "#!/bin/sh\necho username=x\necho password=$PORELO_GIT_CREDENTIAL_TOKEN\n");
        Files.setPosixFilePermissions(
                binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        System.setProperty(PoreloBinary.NAMED, binary.toString());
        try {
            final PoreloContext context =
                    new PoreloContext(
                            new org.fuin.porelo.core.process.ProcessCommandRunner(),
                            new PoreloPaths(
                                    org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                    dir.resolve("bin")),
                            arguments -> 0,
                            name -> "FORGE_TOKEN".equals(name) ? "tok-variable" : null);
            final Path file = context.paths().xdg().config().resolve("credentials.yml");
            Files.createDirectories(file.getParent());
            Files.writeString(
                    file,
                    TestCredentials.yaml(
                            "https://forge.example.org/acme/", "token", "env", "FORGE_TOKEN"));
            final String address = "https://forge.example.org/acme/o.git";

            try (var lease = OrganizationAccess.lent(context, null).lend(address)) {
                assertThat(lease.environment())
                        .as("no bookkeeping of ours goes to git")
                        .containsOnlyKeys(
                                "PORELO_GIT_CREDENTIAL_TOKEN",
                                "GIT_TERMINAL_PROMPT",
                                "GIT_ASKPASS",
                                "SSH_ASKPASS_REQUIRE");
                final java.util.List<String> command =
                        new java.util.ArrayList<>(java.util.List.of("git"));
                command.addAll(lease.arguments());
                command.addAll(java.util.List.of("credential", "fill"));
                final ProcessBuilder builder =
                        new ProcessBuilder(command).redirectErrorStream(true);
                builder.environment().clear();
                builder.environment().put("PATH", System.getenv("PATH"));
                builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
                builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
                builder.environment().put("GIT_TERMINAL_PROMPT", "0");
                builder.environment().putAll(lease.environment());
                final Process git = builder.start();
                git.getOutputStream()
                        .write(
                                "protocol=https\nhost=forge.example.org\n\n"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                git.getOutputStream().close();
                final String said =
                        new String(
                                git.getInputStream().readAllBytes(),
                                java.nio.charset.StandardCharsets.UTF_8);
                assertThat(git.waitFor()).as(said).isZero();
                assertThat(said).contains("password=tok-variable");
            }
        } finally {
            System.clearProperty(PoreloBinary.NAMED);
        }
    }

    @org.junit.jupiter.api.Test
    void a_token_declared_in_a_variable_is_read_from_the_persons_environment() throws Exception {
        final Path file = dir.resolve("credentials.yml");
        Files.writeString(
                file,
                TestCredentials.yaml(
                        "https://forge.example.org/acme/", "token", "env", "FORGE_TOKEN"));

        assertThat(
                        OrganizationAccess.forgeToken(
                                found -> null,
                                url -> declaredFor(CredentialRegistry.read(file), url),
                                name -> "FORGE_TOKEN".equals(name) ? " tok-variable\n" : null,
                                ForgeAddress.of("https://forge.example.org/acme/o.git")))
                .isEqualTo("tok-variable");
    }

    /**
     * Harm guarded: a person's sign-in token, or a token declared for fetching and pushing, used to
     * make repositories, deploy keys or memberships at the organization: only a token declared for
     * the admin function goes there.
     */
    @ParameterizedTest
    @CsvSource({
        "'', ''",
        "git, ''",
        "git, fetch push",
        "review, admin",
        "git, admin push",
    })
    void only_a_token_declared_for_admin_answers_an_organization_admin_call(
            final String service, final String functions) {
        final var scope =
                service.isEmpty()
                        ? null
                        : new org.fuin.porelo.core.credential.Credential.Scope(
                                service,
                                functions.isEmpty()
                                        ? java.util.List.of()
                                        : java.util.List.of(functions.split(" ")));
        final var found =
                new org.fuin.porelo.core.credential.Credential(
                        "marker",
                        new org.fuin.porelo.core.credential.Credential.Instance(
                                "git", "https://forge.example.org/", null),
                        scope,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        java.util.Map.of(),
                        java.util.Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false);

        assertThat(
                        OrganizationAccess.adminToken(
                                each -> new VaultEntry("tok-admin", "token"),
                                url -> found,
                                name -> null,
                                ForgeAddress.of("https://forge.example.org/acme/o.git")))
                .isEqualTo(
                        functions.contains("admin") && "git".equals(service) ? "tok-admin" : null);
    }

    @org.junit.jupiter.api.Test
    void the_refusal_names_the_line_that_declares_an_admin_token() {
        assertThat(
                        OrganizationAccess.adminMissing(
                                ForgeAddress.of("https://forge.example.org/acme/o.git")))
                .contains(
                        "porelo credentials declare --id <id> --instance git@https://forge.example.org/"
                                + " --holder PERSON --service git:admin --kind token");
    }

    private static org.fuin.porelo.core.credential.@org.jspecify.annotations.Nullable Credential
            declaredFor(final CredentialRegistry registry, final String url) {
        return registry.all().stream()
                .filter(each -> each.covers(CredentialRegistry.normalise(url)))
                .findFirst()
                .orElse(null);
    }
}
