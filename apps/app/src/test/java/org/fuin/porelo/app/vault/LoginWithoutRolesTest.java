package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.recording.BareRuntime;
import org.fuin.porelo.runtime.recording.LackingRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins that a login and a sign-in over a runtime without the image or the host role are refused by
 * the role's name at their entry, before the agents, a lock, a sweep or the vault are touched.
 */
class LoginWithoutRolesTest {

    private static final String AGENT = "example";

    @TempDir Path dir;

    /** Every part a login touches after its entry, each said here when it is. */
    private final List<String> touched = new ArrayList<>();

    private final StringWriter out = new StringWriter();

    private PoreloContext context(final ContainerRuntime runtime) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        command -> {
                            touched.add("terminal");
                            return 0;
                        })
                .withRuntimes(settings -> runtime);
    }

    private AgentLogin login(final PoreloContext context, final ContainerRuntime runtime) {
        return new AgentLogin(
                context,
                new AgentLogin.Parts(
                        () -> {
                            touched.add("agents");
                            throw new IllegalStateException("the agents were opened");
                        },
                        new AgentLogin.Vault() {
                            @Override
                            public boolean exists() {
                                touched.add("vault");
                                return true;
                            }

                            @Override
                            public boolean hasPassphrase() {
                                touched.add("vault");
                                return true;
                            }

                            @Override
                            public void slots() {
                                touched.add("vault");
                            }

                            @Override
                            public void read(final VaultFile.Opener opener) {
                                touched.add("vault");
                            }
                        },
                        new AgentLogin.Opening() {
                            @Override
                            public Optional<VaultFile.Opener> opener() {
                                touched.add("opening");
                                return Optional.empty();
                            }

                            @Override
                            public Optional<VaultFile.Opener> atTerminal(final PrintWriter said) {
                                touched.add("opening");
                                return Optional.empty();
                            }

                            @Override
                            public Optional<VaultFile.Opener> unlocking(final PrintWriter err) {
                                touched.add("opening");
                                return Optional.empty();
                            }
                        },
                        () -> runtime,
                        provider -> {
                            touched.add("tokens");
                            throw new IllegalStateException("the token endpoint was asked");
                        }));
    }

    private void assertNothingTouched(
            final PoreloContext context, final RecordingRuntime.State state) {
        assertThat(touched).as("no agent, vault, opener or terminal").isEmpty();
        assertThat(AgentLogin.lockFile(context, AGENT)).as("no lock").doesNotExist();
        assertThat(AgentLogin.containerFile(context, AGENT)).as("no container").doesNotExist();
        assertThat(state.asked).as("nothing asked of the runtime").isEmpty();
    }

    @Test
    void aLoginWithoutTheImageRoleIsRefusedByItsName() {
        final BareRuntime runtime = new BareRuntime();
        final PoreloContext context = context(runtime);

        final AgentLogin.Result result =
                login(context, runtime).login(AGENT, false, false, new PrintWriter(out, true));

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail())
                .isEqualTo(
                        "a login needs the container runtime's image role, which this machine's"
                                + " runtime does not have: it builds and holds no images of its"
                                + " own");
        assertNothingTouched(context, runtime.state());
    }

    @Test
    void aSignInWithoutTheRolesIsRefusedByTheirName() {
        final BareRuntime runtime = new BareRuntime();
        final PoreloContext context = context(runtime);

        final AgentLogin.Result result =
                login(context, runtime)
                        .signIn(
                                AGENT,
                                false,
                                false,
                                container -> touched.add("started " + container),
                                new PrintWriter(out, true));

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail())
                .isEqualTo(
                        "a login needs the container runtime's image role, which this machine's"
                                + " runtime does not have: it builds and holds no images of its"
                                + " own");
        assertNothingTouched(context, runtime.state());
    }

    @Test
    void namesTheImageRoleFirstAndTheHostRoleWhereOnlyItIsMissing() {
        final BareRuntime runtime = new BareRuntime();

        assertThat(AgentLogin.lackingRole(runtime.images(), runtime.host()))
                .as("the image role is named first")
                .contains("image role");
        final RecordingRuntime recording = new RecordingRuntime();
        assertThat(AgentLogin.lackingRole(recording.images(), recording.host())).isNull();
        assertThat(AgentLogin.lackingRole(recording.images(), Optional.empty()))
                .contains("host role");
    }

    @Test
    void namesNoLoginAsAWayOutWhereEitherRoleIsMissing() {
        final AgentDefinition definition =
                AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                                name: example
                                binary: example-cli
                                git_identity:
                                  name: Example
                                  email: noreply@example.com
                                headless:
                                  prompt_flag: "-p"
                                config_dir: %s
                                login:
                                  arguments: [auth, login]
                                  flow: device-code
                                """
                                        .formatted(dir)),
                        "test.yaml");

        assertThat(AgentLogin.signsInHere(offSsh(new RecordingRuntime()), definition))
                .as("with both roles")
                .isTrue();
        assertThat(AgentLogin.signsInHere(offSsh(LackingRuntime.withoutImages()), definition))
                .as("without the image role")
                .isFalse();
        assertThat(AgentLogin.signsInHere(offSsh(LackingRuntime.withoutHost()), definition))
                .as("without the host role")
                .isFalse();
    }

    /** A context over the runtime given, reached from no SSH connection. */
    private PoreloContext offSsh(final ContainerRuntime runtime) {
        final PoreloContext base = context(runtime);
        return new PoreloContext(new FakeCommandRunner(), base.paths(), command -> 0, name -> null)
                .withRuntimes(settings -> runtime);
    }
}
