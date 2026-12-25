package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** That no change of what reaches a repository goes unseen: each input is changed once here. */
class AccessStampTest {

    private static final String TYPED = "correct horse";

    @TempDir Path dir;

    private PoreloContext context;

    private Path project;

    private @Nullable String agent = "/run/agent-one";

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin"),
                                        dir.resolve("hooks"),
                                        dir.resolve("packaged"),
                                        dir.resolve("porelo-host"),
                                        dir.resolve("host")),
                                arguments -> 0)
                        .withEnvironment(name -> name.equals("SSH_AUTH_SOCK") ? agent : null)
                        .asking(prompt -> TYPED.toCharArray());
        project = Files.writeString(dir.resolve("project.yml"), "one");
    }

    private @Nullable AccessStamp stamp() {
        return stamp("demo", project, Map.of("GIT_CONFIG_GLOBAL", "/dev/null"));
    }

    /** One with nothing of this machine: its variables and its git's settings are the test's. */
    private @Nullable AccessStamp stamp(
            final String name, final Path file, final Map<String, String> variables) {
        final AccessStamp.Parts real = AccessStamp.Parts.of(context);
        return AccessStamp.of(
                new AccessStamp.Parts(
                        real.paths(),
                        real.knownHosts(),
                        real.organization(),
                        dir.resolve("system-gitconfig"),
                        real.hostVault(),
                        real.open(),
                        real.agent(),
                        () -> variables),
                name,
                file);
    }

    static Stream<String> files() {
        return Stream.of(
                "vault",
                "credentials",
                "known hosts",
                "kept addresses",
                "project's file",
                "organization's project",
                "host's file of the project",
                "organization's file",
                "forge settings",
                "host's kind",
                "certificates",
                "netrc",
                "git's file",
                "git's other file",
                "git's file of the machine");
    }

    private Path file(final String name) {
        final PoreloPaths paths = context.paths();
        final Path host = dir.resolve("host");
        return switch (name) {
            case "vault" -> paths.vault().vaultFile();
            case "credentials" -> paths.vault().credentialRegistry();
            case "known hosts" -> paths.xdg().state().resolve("known_hosts");
            case "kept addresses" -> paths.projects().subtreeSources();
            case "project's file" -> project;
            case "organization's project" ->
                    paths.projects().organizationProjects().resolve("demo.json");
            case "host's file of the project" -> host.resolve("organization/projects/demo.json");
            case "organization's file" -> paths.xdg().config().resolve("organization.yml");
            case "forge settings" -> host.resolve("forge.conf");
            case "host's kind" -> host.resolve("host.yml");
            case "certificates" -> paths.caCertificates();
            case "netrc" -> dir.resolve(".netrc");
            case "git's file" -> dir.resolve(".gitconfig");
            case "git's other file" -> paths.xdg().config().resolveSibling("git").resolve("config");
            case "git's file of the machine" -> dir.resolve("system-gitconfig");
            default -> throw new IllegalArgumentException(name);
        };
    }

    @ParameterizedTest
    @MethodSource("files")
    void aFileMadeRewrittenOrReplacedIsAChange(final String name) throws Exception {
        final Path file = file(name);
        if (name.equals("vault")) {
            // One no reader takes for a vault gives no stamp at all.
            context.vault().write(Map.of(), TYPED.toCharArray());
        } else {
            Files.createDirectories(file.getParent());
            Files.deleteIfExists(file);
        }
        final AccessStamp absent = stamp();
        assertThat(absent).isNotNull().isEqualTo(stamp());
        if (name.equals("vault")) {
            context.vault().write(Map.of(), TYPED.toCharArray());
        } else {
            Files.writeString(file, "aaaa");
        }
        final AccessStamp made = stamp();
        assertThat(made).isNotNull().isNotEqualTo(absent).isEqualTo(stamp());

        // The same size and the same time: only which file it is, and when that changed, tell.
        final FileTime time = Files.getLastModifiedTime(file);
        final Path other = Files.copy(file, file.resolveSibling("other"));
        Files.setLastModifiedTime(other, time);
        Files.move(other, file, StandardCopyOption.REPLACE_EXISTING);
        assertThat(stamp()).as("replaced").isNotEqualTo(made);
    }

    @Test
    void theVaultOpenedAndAnotherAgentNamedAreChanges() {
        context.vault().write(Map.of(), TYPED.toCharArray());
        final AccessStamp shut = stamp();
        context.requireOpener();
        final AccessStamp open = stamp();
        assertThat(open).isNotNull().isNotEqualTo(shut);
        agent = "/run/agent-two";
        assertThat(stamp()).isNotEqualTo(open);
    }

    @Test
    void anAdapterAddedReplacedOrRemovedIsAChange() throws Exception {
        final AccessStamp none = stamp();
        final Path folder =
                Files.createDirectories(
                        context.paths().adapterRoots().getFirst().resolve("forge-a"));
        final Path adapter = Files.writeString(folder.resolve("adapter"), "one");
        final AccessStamp added = stamp();
        assertThat(added).isNotNull().isNotEqualTo(none);
        Files.writeString(adapter, "two2");
        final AccessStamp replaced = stamp();
        assertThat(replaced).isNotNull().isNotEqualTo(added);
        Files.delete(adapter);
        assertThat(stamp()).isNotNull().isNotEqualTo(replaced);
    }

    @Test
    void anotherProjectHasAnotherStamp() {
        assertThat(stamp("other", project, Map.of())).isNotEqualTo(stamp());
    }

    // Harm: git follows a setting to a file, a key or an address no stamp looks at.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "[include]\n\tpath = other\n",
                "[includeIf \"gitdir:~/\"]\n\tpath = other\n",
                "[user]\n\tname = x\n[HTTP \"https://forge.example\"]\n\tcookieFile = c\n",
                "[url \"git@forge.example:\"]\n\tinsteadOf = https://forge.example/\n"
            })
    void aGitConfigurationThatLeadsElsewhereGivesNoStamp(final String said) throws Exception {
        final Path file = Files.writeString(dir.resolve(".gitconfig"), "[user]\n\tname = x\n");
        assertThat(stamp()).isNotNull();
        Files.writeString(file, said);
        assertThat(stamp()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GIT_CONFIG_GLOBAL",
                "GIT_SSL_KEY",
                "GIT_DIR",
                "NETRC",
                "SSL_CERT_FILE",
                "SSL_CERT_DIR"
            })
    void aVariableThatNamesGitAFileGivesNoStamp(final String variable) {
        assertThat(stamp("demo", project, Map.of(variable, "/some/file"))).isNull();
    }

    @Test
    void aFileThatCannotBeLookedAtGivesNoStamp() throws Exception {
        final Path loop = dir.resolve("loop");
        Files.createSymbolicLink(loop, loop);
        assertThat(stamp("demo", loop, Map.of())).isNull();
    }
}
