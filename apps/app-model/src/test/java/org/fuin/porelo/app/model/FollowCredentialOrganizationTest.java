package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * What the organization's declared credential lends a fork of the same repository: a token, and
 * nothing that is no token.
 */
@Isolated
class FollowCredentialOrganizationTest {

    private static final String ORGANIZATION = "https://forge.example.org/acme/organization.git";

    private static final String FORK = "https://forge.example.org/alice/organization.git";

    @TempDir Path dir;

    @Test
    void aKeyDeclaredForTheOrganizationIsNotLentToAFork() throws Exception {
        assertThat(opened("ssh-key", Credential.Source.FILE))
                .as("what a key declared for the organization opens for a fork")
                .isNull();
    }

    @Test
    void aSignInDeclaredForTheOrganizationIsNotLentToAFork() throws Exception {
        assertThat(opened("basic", Credential.Source.ENVIRONMENT))
                .as("what a sign-in declared for the organization opens for a fork")
                .isNull();
    }

    @Test
    void aTokenDeclaredForTheOrganizationIsLentToAFork() throws Exception {
        try (FollowCredential lent = opened("token", Credential.Source.ENVIRONMENT)) {
            assertThat(lent)
                    .as("what a token declared for the organization opens for a fork")
                    .isNotNull();
        }
    }

    /**
     * Opens the fork's credential on a machine that declares one of the kind for the organization.
     */
    private FollowCredential opened(final String kind, final Credential.Source source)
            throws Exception {
        final String previous = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, dir.resolve("porelo").toString());
        try {
            return FollowCredential.openForOrganization(
                    machine(kind, source), FORK, new OrganizationForge(ORGANIZATION, null));
        } finally {
            if (previous == null) System.clearProperty(PoreloBinary.NAMED);
            else System.setProperty(PoreloBinary.NAMED, previous);
        }
    }

    /** A machine whose registry declares one credential of the kind for the organization. */
    private PoreloContext machine(final String kind, final Credential.Source source)
            throws Exception {
        final Path key = dir.resolve("organization-key");
        Files.writeString(key, "marker\n");
        final Credential declared =
                new Credential(
                        "organization",
                        Credential.Instance.at("git", "https://forge.example.org/acme/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        "ssh-key".equals(kind) ? null : new Credential.Account(null, "alice"),
                        kind,
                        Map.of(),
                        Map.of(),
                        source,
                        source == Credential.Source.FILE ? key.toString() : "ORGANIZATION_SECRET",
                        null,
                        false);
        final PoreloContext machine =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        args -> 0,
                        Map.of("ORGANIZATION_SECRET", "marker")::get);
        final Path declarations = machine.paths().xdg().config().resolve("credentials.yml");
        Files.createDirectories(declarations.getParent());
        Files.writeString(
                declarations,
                org.fuin.porelo.contracts.base.Json.write(
                                Map.of("credentials", List.of(declared.asMap())))
                        + "\n");
        return machine;
    }
}
