package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which key the host lends for an upstream reached over ssh: the gate's fetch and the push an
 * online task's gate passes on use it, and no container holds it.
 */
class OnlineSshKeyTest {

    private static final String UPSTREAM = "git@github.com:porelo-ai/porelo-test-2.git";

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    @Test
    void theKeyTheProjectDeclaredForItsUpstreamIsTheOneTheAgentSignsWith() throws IOException {

        // The machine held the project's deploy keys and no 'ssh.default', and the key was looked
        // for by that fixed name: nothing could be lent, and nothing could be pushed.
        final PoreloContext context = context();
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                "deploy:porelo-test-project:porelo-test-2",
                                "ssh-key",
                                org.fuin.porelo.core.credential.CredentialRegistry.normalise(
                                        UPSTREAM),
                                null,
                                "any",
                                Credential.Source.VAULT));

        assertThat(FollowCredential.sshKeyFor(context, UPSTREAM))
                .isEqualTo("deploy-porelo-test-project-porelo-test-2");
        assertThat(
                        FollowCredential.sshKeyFor(
                                context, "https://github.com/porelo-ai/porelo-test-2.git"))
                .as("not an ssh address")
                .isNull();
    }
}
