package org.fuin.porelo.app.vault.parts;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentLoginParts;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.supervisor.TokenPurchase;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a sign-in is made of the parts it is handed: the agents, the vault's state, what opens
 * it, the container runtime and the token endpoint, each a stand-in here, from outside the vault's
 * package.
 */
class AgentLoginPartsTest {

    private static final char[] PASSPHRASE = "fake-passphrase".toCharArray();

    private static final String TOKEN = "fake-token-text";

    /** What the stand-in parts were asked, in order. */
    private final List<String> asked = Collections.synchronizedList(new ArrayList<>());

    /** Each opener the stand-in vault was asked to open with. */
    private final List<VaultFile.Opener> read = Collections.synchronizedList(new ArrayList<>());

    @Test
    void aSignInOfStandInPartsStoresOnceWithTheOpenerTakenBeforeItAndShowsNoToken(
            @TempDir final Path dir) throws Exception {
        final List<List<String>> executed = Collections.synchronizedList(new ArrayList<>());
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                command -> {
                                    executed.add(List.copyOf(command));
                                    return 0;
                                })
                        // The login has exited: the runtime answers its run as ended.
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.ENDED)
                        .withLimits(LimitFactors.parse("polling=0.1"));
        context.vault().write(new LinkedHashMap<>(), PASSPHRASE.clone());
        final VaultFile.Opener opener = VaultFile.Opener.passphrase(PASSPHRASE.clone());
        final AgentLogin.Signing agent =
                new AgentLogin.Signing(
                        "example",
                        definition(dir.resolve("agent-config")),
                        directory -> Optional.of(Credential.of("oauth", TOKEN)));
        final AgentLogin.Parts parts =
                new AgentLogin.Parts(
                        () -> agents(agent),
                        vault(),
                        opening(opener),
                        () -> {
                            asked.add("runtime");
                            return context.runtime();
                        },
                        AgentLoginPartsTest::tokens);
        final StringWriter out = new StringWriter();

        final AgentLogin.Result result =
                AgentLoginParts.of(context, parts)
                        .login("example", false, false, new PrintWriter(out, true));

        assertThat(result.outcome()).as(result.detail()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(result.name()).isEqualTo("example");
        assertThat(result.length()).isEqualTo(TOKEN.length());
        assertThat(context.vault().read(PASSPHRASE.clone()).get("example").value())
                .as("the token is stored in the vault")
                .isEqualTo(TOKEN);
        assertThat(read)
                .as("the vault is asked once, with the opener taken before the login")
                .containsExactly(opener);
        assertThat(asked)
                .as("the agents stay open for the whole sign-in, the opener is taken once")
                .containsSubsequence("agents opened", "opener at the terminal", "agents closed")
                .containsOnlyOnce("opener at the terminal")
                .contains("runtime");
        assertThat(executed)
                .as("the agent's own login ran, in the container")
                .anySatisfy(
                        line ->
                                assertThat(line.subList(line.size() - 2, line.size()))
                                        .containsExactly("echo", "marker"));
        assertThat(executed)
                .as("no command line carries the token")
                .allSatisfy(line -> assertThat(line).noneMatch(each -> each.contains(TOKEN)));
        assertThat(out.toString() + result).as("the token reaches no line").doesNotContain(TOKEN);
        assertThat(FileLocks.free(AgentLogin.lockFile(context, "example")))
                .as("the sign-in's lock is freed at its end")
                .isTrue();
    }

    private AgentLogin.Agents agents(final AgentLogin.Signing agent) {
        asked.add("agents opened");
        return new AgentLogin.Agents() {
            @Override
            public Optional<AgentLogin.Signing> find(final String name) {
                return agent.name().equals(name) ? Optional.of(agent) : Optional.empty();
            }

            @Override
            public List<String> names() {
                return List.of(agent.name());
            }

            @Override
            public void close() {
                asked.add("agents closed");
            }
        };
    }

    private AgentLogin.Vault vault() {
        return new AgentLogin.Vault() {
            @Override
            public boolean exists() {
                return true;
            }

            @Override
            public boolean hasPassphrase() {
                return true;
            }

            @Override
            public void slots() {
                asked.add("slots");
            }

            @Override
            public void read(final VaultFile.Opener opener) {
                read.add(opener);
            }
        };
    }

    private AgentLogin.Opening opening(final VaultFile.Opener opener) {
        return new AgentLogin.Opening() {
            @Override
            public Optional<VaultFile.Opener> opener() {
                asked.add("opener");
                return Optional.of(opener);
            }

            @Override
            public Optional<VaultFile.Opener> atTerminal(final PrintWriter out) {
                asked.add("opener at the terminal");
                return Optional.of(opener);
            }

            @Override
            public Optional<VaultFile.Opener> unlocking(final PrintWriter err) {
                throw new AssertionError("a sign-in asks nobody to unlock");
            }
        };
    }

    private static AgentLogin.TokenAsking tokens() {
        return new AgentLogin.TokenAsking() {
            @Override
            public Credential pick(
                    final Credential value, final Clock clock, final LimitFactors limits) {
                return value;
            }

            @Override
            public TokenPurchase purchase(final TokenPurchase.Refresh refresh, final Clock clock) {
                throw new AssertionError("a sign-in that names no refresh token renews nothing");
            }
        };
    }

    private static AgentDefinition definition(final Path configDirectory) {
        return AgentDefinitionReader.read(
                new StringReader(
                        """
                        name: example
                        binary: echo
                        git_identity:
                          name: Example
                          email: noreply@example.com
                        headless:
                          prompt_flag: '-p'
                        config_dir: %s
                        login:
                          arguments: [marker]
                          flow: paste-code
                        """
                                .formatted(configDirectory)),
                "test.yaml");
    }
}
