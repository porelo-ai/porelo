package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.fuin.porelo.app.ForgeKeyPageFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.organization.access.FetchAccess;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a fetch through a host's own gate uses. Harm guarded: a token that opens the forge as this
 * person goes to that gate alone, and shows in nothing.
 */
class HostForgeAccessTest {

    private static final String GATE = "http://127.0.0.1:3000/acme/demo.git";

    private static final String TOKEN = "token-of-the-person";

    @TempDir private Path dir;

    @BeforeEach
    void theHostsForge() throws Exception {
        for (final XdgPaths xdg :
                List.of(
                        XdgPaths.of(name -> dir.resolve(name).toString(), dir),
                        XdgPaths.of(name -> null, dir))) {
            final PoreloContext context =
                    new PoreloContext(
                            answering(0, ""), new PoreloPaths(xdg, dir.resolve("bin")), args -> 0);
            final Path conf = context.paths().hostDirectory().resolve("forge.conf");
            java.nio.file.Files.createDirectories(conf.getParent());
            java.nio.file.Files.writeString(conf, "adapter=forge-a\ngit_port=3000\n");
            ForgeKeyPageFixture.installHostForge(context, "forge-a", "host-user");
        }
    }

    // Harm: a lend that cannot tell the user name keeps the forge held, and no removal goes on.
    @Test
    void facts_that_do_not_read_refuse_and_leave_the_forge_free() throws Exception {
        final Path features = java.nio.file.Files.createDirectories(dir.resolve("features"));
        java.nio.file.Files.createFile(features.resolve("forge.lock"));
        java.nio.file.Files.createDirectory(features.resolve("forge.d"));
        final var locks = org.fuin.porelo.core.feature.FeatureLocks.at(features);
        final PoreloContext context =
                new PoreloContext(
                        command -> {
                            commands.add(command);
                            return answering(0, TOKEN + "\n").run(command);
                        },
                        new PoreloPaths(
                                XdgPaths.of(name -> dir.resolve(name).toString(), dir),
                                dir.resolve("bin")),
                        args -> 0,
                        name -> null);
        ForgeKeyPageFixture.installHostForge(context, "forge-a", null);
        final HostForgeAccess access =
                new HostForgeAccess(context, GATE, FetchAccess.NONE, () -> true, () -> true, locks);

        assertThatThrownBy(() -> access.lend(GATE))
                .isInstanceOf(HostForgeAccess.Denied.class)
                .hasMessageContaining("forge-a")
                .extracting(ex -> ((HostForgeAccess.Denied) ex).code())
                .isEqualTo(69);

        assertThat(commands).as("no token was asked for").isEmpty();
        final var taken = locks.take("forge");
        assertThat(taken).isInstanceOf(org.fuin.porelo.core.feature.FeatureLocks.Taken.class);
        ((org.fuin.porelo.core.feature.FeatureLocks.Taken) taken).lock().close();
    }

    private final List<Command> commands = new ArrayList<>();

    private HostForgeAccess access(final @Nullable String fetchFrom, final CommandRunner helper) {
        return new HostForgeAccess(
                new PoreloContext(
                        command -> {
                            commands.add(command);
                            return helper.run(command);
                        },
                        new PoreloPaths(
                                XdgPaths.of(name -> dir.resolve(name).toString(), dir),
                                dir.resolve("bin")),
                        args -> 0,
                        name -> null),
                fetchFrom,
                FetchAccess.NONE,
                () -> true,
                () -> true);
    }

    @Test
    void a_lend_while_the_forge_is_being_taken_out_is_refused_saying_so() throws Exception {
        final Path features = java.nio.file.Files.createDirectories(dir.resolve("features"));
        java.nio.file.Files.createFile(features.resolve("forge.lock"));
        java.nio.file.Files.createDirectory(features.resolve("forge.d"));
        final org.fuin.porelo.core.feature.FeatureLocks locks =
                org.fuin.porelo.core.feature.FeatureLocks.at(features);
        final HostForgeAccess access =
                new HostForgeAccess(
                        new PoreloContext(
                                command -> {
                                    commands.add(command);
                                    return answering(0, TOKEN + "\n").run(command);
                                },
                                new PoreloPaths(
                                        XdgPaths.of(name -> dir.resolve(name).toString(), dir),
                                        dir.resolve("bin")),
                                args -> 0,
                                name -> null),
                        GATE,
                        FetchAccess.NONE,
                        () -> true,
                        () -> true,
                        locks);
        final var removal = (org.fuin.porelo.core.feature.FeatureLocks.Taken) locks.take("forge");
        try (AutoCloseable taken = removal.lock()) {
            assertThatThrownBy(() -> access.lend(GATE))
                    .isInstanceOf(HostForgeAccess.Denied.class)
                    .hasMessageContaining("forge is being taken out")
                    .extracting(ex -> ((HostForgeAccess.Denied) ex).code())
                    .isEqualTo(75);
        }
        assertThat(commands).as("the host's helper was not asked").isEmpty();

        try (FetchAccess.Lease lease = access.lend(GATE)) {
            assertThat(locks.take("forge"))
                    .as("the fetch holds the forge while it has its token")
                    .isInstanceOf(org.fuin.porelo.core.feature.FeatureLocks.HeldBy.class);
        }
        assertThat(features.resolve("forge.d")).isEmptyDirectory();
    }

    private static CommandRunner answering(final int code, final String out) {
        return command -> new CommandResult(command, code, out, out);
    }

    @Test
    void it_asks_the_hosts_helper_with_nothing_on_its_input() {
        final Path program = dir.resolve("XDG_DATA_HOME/porelo/host/usr/sbin/porelo-host");
        access(GATE, answering(0, TOKEN + "\n")).lend(GATE).close();

        assertThat(commands)
                .singleElement()
                .satisfies(
                        command -> {
                            assertThat(command.arguments())
                                    .as("a fetch asks the helper owned by its context")
                                    .containsExactly(
                                            HostForgeLending.SUDO.toString(),
                                            "-n",
                                            program.toString(),
                                            "forge",
                                            "lend-token");
                            assertThat(command.input()).isEmpty();
                            assertThat(command.inheritsEnvironment())
                                    .as("the session's own variables, which the host refuses")
                                    .isFalse();
                            assertThat(command.environment())
                                    .isEqualTo(HostForgeLending.HOST_ENVIRONMENT);
                        });
    }

    @Test
    void the_token_goes_to_git_as_a_header_in_the_environment_and_only_there() {
        try (FetchAccess.Lease lease = access(GATE, answering(0, TOKEN + "\n")).lend(GATE)) {
            assertThat(lease.environment())
                    .containsEntry("GIT_CONFIG_COUNT", "2")
                    .as("named for the host's forge alone, so a rewritten address does not take it")
                    .containsEntry("GIT_CONFIG_KEY_0", "http.http://127.0.0.1:3000/.extraHeader")
                    .containsEntry(
                            "GIT_CONFIG_VALUE_0",
                            "Authorization: Basic "
                                    + Base64.getEncoder()
                                            .encodeToString(
                                                    ("host-user:" + TOKEN)
                                                            .getBytes(StandardCharsets.UTF_8)))
                    .containsEntry("GIT_CONFIG_KEY_1", "http.followRedirects")
                    .containsEntry("GIT_CONFIG_VALUE_1", "false")
                    .containsEntry("GIT_ALLOW_PROTOCOL", "http");
            assertThat(lease.arguments()).isEmpty();
            assertThat(Command.of("git").withEnvironment(lease.environment()).toString())
                    .as("a command's words, which a failure names")
                    .doesNotContain(TOKEN)
                    .doesNotContain(
                            Base64.getEncoder()
                                    .encodeToString(TOKEN.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void the_lease_names_the_token_it_lent_so_a_forge_echo_is_taken_out_of_gits_words() {
        try (FetchAccess.Lease lease = access(GATE, answering(0, TOKEN + "\n")).lend(GATE)) {
            assertThat(lease.lent())
                    .contains(
                            TOKEN,
                            Base64.getEncoder()
                                    .encodeToString(
                                            ("host-user:" + TOKEN)
                                                    .getBytes(StandardCharsets.UTF_8)));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://127.0.0.1:3000/acme/demo.git",
                "http://127.0.0.1/acme/demo.git",
                "http://127.0.0.1:3000",
                "http://127.0.0.1.example.org:3000/acme/demo.git",
                "http://localhost:3000/acme/demo.git",
                "http://me@127.0.0.1:3000/acme/demo.git",
                "http://127.0.0.2:3000/acme/demo.git",
                "http://127.0.0.1:3000/acme/demo.git?x=1",
                "git@forge.example.org:acme/demo.git",
                "https://forge.example.org/acme/demo.git"
            })
    void no_other_shape_of_address_asks_though_the_host_file_names_it(final String address) {
        final HostForgeAccess access = access(address, answering(0, TOKEN));

        assertThat(access.asksFor(address)).isFalse();
        assertThat(access.lend(address)).isSameAs(FetchAccess.Lease.EMPTY);
        assertThat(commands).isEmpty();
    }

    @Test
    void the_gate_asks_nothing_when_the_host_file_names_another_or_none() {
        final String other = "http://127.0.0.1:4000/acme/demo.git";

        assertThat(access(other, answering(0, TOKEN)).lend(GATE)).isSameAs(FetchAccess.Lease.EMPTY);
        assertThat(access(null, answering(0, TOKEN)).lend(GATE)).isSameAs(FetchAccess.Lease.EMPTY);
        assertThat(commands).isEmpty();
    }

    @Test
    void sixty_five_is_a_refusal_and_it_holds_nothing_the_helper_said() {
        assertThatThrownBy(() -> access(GATE, answering(65, TOKEN)).lend(GATE))
                .isInstanceOfSatisfying(
                        HostForgeAccess.Denied.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(65);
                            assertThat(ex.reason()).isEqualTo("refused-state");
                            assertThat(ex.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @ParameterizedTest
    @ValueSource(ints = {69, 1, 64, 73, 77, 78, 126})
    void anything_else_cannot_say_and_it_holds_nothing_the_helper_said(final int code) {
        assertThatThrownBy(() -> access(GATE, answering(code, TOKEN)).lend(GATE))
                .isInstanceOfSatisfying(
                        HostForgeAccess.Denied.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(69);
                            assertThat(ex.reason()).isEqualTo("cannot-say");
                            assertThat(ex.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aMissingHostToolRefusesWithItsInstallationAction() {
        final HostForgeAccess missing =
                new HostForgeAccess(
                        new PoreloContext(
                                command -> new CommandResult(command, 1, "", "missing"),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                args -> 0),
                        GATE,
                        FetchAccess.NONE,
                        () -> false,
                        () -> true);
        assertThatThrownBy(() -> missing.lend(GATE))
                .isInstanceOfSatisfying(
                        HostForgeAccess.Denied.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(69);
                            assertThat(ex.getMessage())
                                    .contains("/usr/sbin/porelo-host", "install");
                        });
    }

    @Test
    void a_helper_that_cannot_run_cannot_say() {
        final CommandRunner absent =
                command -> {
                    throw new CommandException(command, new java.io.IOException("no sudo"));
                };

        assertThatThrownBy(() -> access(GATE, absent).lend(GATE))
                .isInstanceOfSatisfying(
                        HostForgeAccess.Denied.class, ex -> assertThat(ex.code()).isEqualTo(69));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n", "   \n", "two\nlines\n", "with space\n", "evil\r\nX: y"})
    void what_is_no_single_token_cannot_say_rather_than_becoming_a_header(final String out) {
        assertThatThrownBy(() -> access(GATE, answering(0, out)).lend(GATE))
                .isInstanceOfSatisfying(
                        HostForgeAccess.Denied.class, ex -> assertThat(ex.code()).isEqualTo(69));
    }

    @Test
    void aMachineWithTheHostProgramAndNoForgeConfAsksNothing() {
        final HostForgeAccess noForge =
                new HostForgeAccess(
                        new PoreloContext(
                                command -> {
                                    commands.add(command);
                                    return new CommandResult(command, 0, TOKEN + "\n", "");
                                },
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                args -> 0),
                        GATE,
                        FetchAccess.NONE,
                        () -> true,
                        () -> false);
        assertThat(noForge.asksFor(GATE)).isFalse();
        noForge.lend(GATE).close();
        assertThat(commands).as("the host program is never asked").isEmpty();
    }

    @Test
    void theMachinesForgeIsReadFromRootsForgeConfUnderTheHostDirectory() throws Exception {
        final PoreloContext context =
                new PoreloContext(
                        command -> new CommandResult(command, 0, TOKEN + "\n", ""),
                        new PoreloPaths(
                                XdgPaths.of(name -> dir.resolve(name).toString(), dir),
                                dir.resolve("bin")),
                        args -> 0,
                        name -> null);
        final Path conf = context.paths().hostDirectory().resolve("forge.conf");
        java.nio.file.Files.createDirectories(conf.getParent());
        java.nio.file.Files.writeString(conf, "name=forge.example.org\ngit_port=3000\n");
        assertThat(new HostForgeAccess(context, GATE, FetchAccess.NONE).asksFor(GATE))
                .as("a forge.conf that is not root's alone names no forge")
                .isFalse();
    }
}
