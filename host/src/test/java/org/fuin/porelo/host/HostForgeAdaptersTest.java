package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Prevents root from executing an adapter another account can replace. */
class HostForgeAdaptersTest {
    /** Among the system's temporary files: a socket's whole path is bounded. */
    @TempDir(factory = TempDirFactory.Standard.class)
    Path shortFolder;

    Path directory;
    Path executable;
    final AtomicReference<Path> untrusted = new AtomicReference<>();
    HostForgeAdapters adapters;

    @BeforeEach
    void setup() throws Exception {
        directory = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "root-adapters-");
        Files.setAttribute(directory, "unix:mode", 0700);
        executable = Files.writeString(directory.resolve("adapter"), "marker");
        Files.setAttribute(executable, "unix:mode", 0700);
        adapters =
                new HostForgeAdapters(
                        directory,
                        shortFolder.resolve("sockets"),
                        path ->
                                new HostForgeAdapters.FileOwner(
                                        path.equals(untrusted.get()) ? 1000 : 0,
                                        path.startsWith(directory) || path.startsWith(shortFolder)
                                                ? (int) Files.getAttribute(path, "unix:mode")
                                                : 0700),
                        LimitFactors.DEFAULT,
                        () -> settings);
    }

    /** The organization's settings on the host; none until a test writes some. */
    private @org.jspecify.annotations.Nullable String settings;

    @Test
    void a_root_owned_file_and_its_directories_are_accepted() throws Exception {
        assertThatCode(() -> adapters.trusted(executable))
                .as("the stand-in owner is root")
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void an_unprivileged_owner_is_refused_for_the_file_or_directory(boolean file) {
        untrusted.set(file ? executable : directory);
        assertThatThrownBy(() -> adapters.trusted(executable))
                .as("root must not run a file owned or replaceable by an account")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining(untrusted.get().toString())
                .hasMessageContaining("not owned by root");
    }

    @ParameterizedTest
    @ValueSource(ints = {0720, 0702})
    void group_or_others_cannot_write_a_file_or_its_directory(int mode) throws Exception {
        for (Path path : java.util.List.of(executable, directory)) {
            Files.setAttribute(path, "unix:mode", mode);
            assertThatThrownBy(() -> adapters.trusted(executable))
                    .as("a mutable adapter path must fail closed")
                    .isInstanceOf(HostRefusal.class)
                    .hasMessageContaining(path.toString())
                    .hasMessageContaining("writable by group or others");
            Files.setAttribute(path, "unix:mode", 0700);
        }
    }

    @Test
    void an_untrusted_directory_is_refused_before_any_adapter_can_be_described() throws Exception {
        final Path folder = Files.createDirectory(directory.resolve("example"));
        Files.setAttribute(folder, "unix:mode", 0700);
        final Path adapter =
                Files.writeString(folder.resolve("adapter"), "#!/bin/sh\nprintf marker\n");
        Files.setAttribute(adapter, "unix:mode", 0700);
        untrusted.set(folder);
        try (var forge = adapters.open("https://forge.example.org", "marker".toCharArray())) {
            assertThatThrownBy(() -> forge.list(ProjectAddress.parse(ProjectFixture.ADDRESS)))
                    .as("an adapter owned by an account is refused before describe")
                    .isInstanceOf(HostRefusal.class)
                    .hasMessageContaining(folder.toString())
                    .hasMessageContaining("not owned by root");
        }
    }

    @Test
    void the_real_owner_reader_refuses_a_group_writable_adapter_ancestor() throws Exception {
        Files.setAttribute(directory, "unix:mode", 0770);
        final var real =
                new HostForgeAdapters(
                        new ProjectFiles(
                                directory, (int) Files.getAttribute(directory, "unix:uid")),
                        LimitFactors.DEFAULT);
        assertThatThrownBy(() -> real.trusted(directory))
                .as("the real mode of the adapter's ancestor is read, regardless of its owner")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining(directory.toString())
                .hasMessageContaining("writable by group or others");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"file-group", "folder-other", "file-owner", "folder-owner", "linked-group"})
    void every_descendant_is_trusted_before_describe_can_run(String kind) throws Exception {
        final Path folder = Files.createDirectory(directory.resolve("example"));
        Files.setAttribute(folder, "unix:mode", 0700);
        final Path adapter =
                Files.writeString(folder.resolve("adapter"), "#!/bin/sh\necho marker\n");
        Files.setAttribute(adapter, "unix:mode", 0700);
        final Path nested = Files.createDirectories(folder.resolve("lib/nested"));
        Files.setAttribute(folder.resolve("lib"), "unix:mode", 0700);
        Files.setAttribute(nested, "unix:mode", 0700);
        Path changed =
                kind.startsWith("folder")
                        ? nested
                        : Files.writeString(nested.resolve("helper"), "marker");
        Files.setAttribute(changed, "unix:mode", 0700);
        if (kind.equals("linked-group")) {
            final Path target = Files.createDirectory(directory.resolve("target"));
            Files.setAttribute(target, "unix:mode", 0700);
            changed = Files.writeString(target.resolve("helper"), "marker");
            Files.setAttribute(changed, "unix:mode", 0700);
            Files.createSymbolicLink(nested.resolve("linked"), target);
        }
        if (kind.endsWith("owner")) untrusted.set(changed);
        else Files.setAttribute(changed, "unix:mode", kind.endsWith("other") ? 0702 : 0720);
        // A linked file may be named through its link or at its target, as the walk meets it.
        final String throughTheLink =
                kind.equals("linked-group")
                        ? nested.resolve("linked").resolve("helper").toString()
                        : changed.toString();
        final String named = changed.toString();
        try (var forge = adapters.open("https://forge.example.org", "marker".toCharArray())) {
            assertThatThrownBy(() -> forge.list(ProjectAddress.parse(ProjectFixture.ADDRESS)))
                    .as("an adapter's mutable dependencies must be refused before execution")
                    .isInstanceOf(HostRefusal.class)
                    .satisfies(
                            refusal ->
                                    assertThat(refusal.getMessage())
                                            .as("the refusal names the changed file")
                                            .containsAnyOf(named, throughTheLink))
                    .hasMessageContaining(
                            kind.endsWith("owner")
                                    ? "not owned by root"
                                    : "writable by group or others");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void adapter_tree_validation_is_bounded_in_depth_and_count(boolean deep) throws Exception {
        Path folder = Files.createDirectory(directory.resolve("example"));
        Files.setAttribute(folder, "unix:mode", 0700);
        for (int i = 0; i < (deep ? 40 : 4200); i++) {
            final Path next =
                    deep
                            ? Files.createDirectory(folder.resolve("nested"))
                            : Files.writeString(folder.resolve("helper-" + i), "marker");
            Files.setAttribute(next, "unix:mode", 0700);
            if (deep) folder = next;
        }
        try (var forge = adapters.open("https://forge.example.org", "marker".toCharArray())) {
            assertThatThrownBy(() -> forge.list(ProjectAddress.parse(ProjectFixture.ADDRESS)))
                    .as("a hostile tree cannot make root's scan unbounded")
                    .isInstanceOf(HostRefusal.class)
                    .hasMessageContaining(deep ? "too deep" : "too large");
        }
    }

    @Test
    void the_adapter_socket_directory_is_private_below_a_trusted_parent() throws Exception {
        final Path sockets = shortFolder.resolve("sockets");
        adapters.socketDirectory();
        assertThat((int) Files.getAttribute(sockets, "unix:mode") & 0777)
                .as("other accounts cannot reach the credential-carrying socket")
                .isEqualTo(0700);
        Files.setAttribute(sockets, "unix:mode", 0750);
        assertThatThrownBy(adapters::socketDirectory)
                .as("an existing socket directory is root's alone")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("not owner-only");
    }

    @Test
    void a_missing_runtime_parent_is_created_with_traverse_permissions() throws Exception {
        final Path sockets = directory.resolve("runtime/forge-adapters");
        final HostForgeAdapters nested =
                new HostForgeAdapters(
                        directory,
                        sockets,
                        path ->
                                new HostForgeAdapters.FileOwner(
                                        0,
                                        path.startsWith(directory)
                                                ? (int) Files.getAttribute(path, "unix:mode")
                                                : 0700),
                        LimitFactors.DEFAULT,
                        () -> settings);
        nested.socketDirectory();
        assertThat((int) Files.getAttribute(sockets.getParent(), "unix:mode") & 0777)
                .as("the common runtime parent remains traversable")
                .isEqualTo(0755);
        assertThat((int) Files.getAttribute(sockets, "unix:mode") & 0777)
                .as("the adapter's sockets remain private")
                .isEqualTo(0700);
    }

    @Test
    void a_symlink_cannot_hide_a_target_owned_by_an_account() throws Exception {
        final Path link = directory.resolve("link");
        Files.createSymbolicLink(link, executable.getFileName());
        untrusted.set(executable);
        assertThatThrownBy(() -> adapters.trusted(link))
                .as("the link target is checked as well as the path used")
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("not owned by root");
    }

    private static final String CENTRAL_SETTINGS =
            "adapter: git\nsettings:\n  repository: git@forge.example.org:acme/organization.git\n";

    /** Installs an adapter for any host; every start but its describe leaves a marker. */
    private Path install(final String name) throws Exception {
        return install(name, null);
    }

    private Path install(final String name, final @org.jspecify.annotations.Nullable String user)
            throws Exception {
        final Path folder = Files.createDirectory(directory.resolve(name));
        Files.setAttribute(folder, "unix:mode", 0700);
        final Path answers = Files.writeString(folder.resolve("answers.json"), "{}");
        Files.setAttribute(answers, "unix:mode", 0600);
        final Path marker = directory.resolveSibling(directory.getFileName() + "-" + name);
        final var stub = new org.fuin.porelo.build.stub.StubReader(answers).describe();
        final Path file =
                Files.writeString(
                        folder.resolve("adapter"),
                        "#!/bin/sh\nif [ \"$1\" = describe ]; then cat <<'EOF'\n"
                                + org.fuin.porelo.contracts.base.Json.write(
                                        new org.fuin.porelo.wire.adapter.AdapterDescription(
                                                        name,
                                                        stub.services(),
                                                        java.util.List.of("https://<host>/"))
                                                .withFacts(
                                                        new org.fuin.porelo.wire.adapter.ForgeFacts(
                                                                java.util.List.of(),
                                                                java.util.List.of(),
                                                                null,
                                                                null,
                                                                java.util.List.of(),
                                                                null,
                                                                null,
                                                                null,
                                                                user,
                                                                null))
                                                .asMap())
                                + "\nEOF\nexit 0; fi\necho started > '"
                                + marker
                                + "'\nexit 1\n");
        Files.setAttribute(file, "unix:mode", 0700);
        return marker;
    }

    private Throwable listing(final String origin) throws Exception {
        try (var forge = adapters.open(origin, "marker-token".toCharArray())) {
            return org.assertj.core.api.Assertions.catchThrowable(
                    () -> forge.list(ProjectAddress.parse(ProjectFixture.ADDRESS)));
        }
    }

    // Harm: a host with two adapters lends the central token to neither, or to the wrong one.
    @Test
    void the_adapter_the_organizations_settings_name_gets_the_token_among_two() throws Exception {
        final Path first = install("forge-a");
        final Path second = install("forge-b");
        settings = CENTRAL_SETTINGS + "  forge_adapter: forge-b\n";

        listing("https://forge.example.org");

        assertThat(second).as("the named adapter was started").exists();
        assertThat(first).as("the other never").doesNotExist();
    }

    // Harm: a host without the named adapter hands the token to another, or blames the token.
    @Test
    void a_named_adapter_that_is_not_installed_is_refused_by_its_name() throws Exception {
        final Path other = install("forge-a");
        settings = CENTRAL_SETTINGS + "  forge_adapter: forge-b\n";

        assertThat(listing("https://forge.example.org"))
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("forge-b")
                .hasMessageContaining("not installed")
                .hasMessageNotContaining("token");
        assertThat(other).doesNotExist();
    }

    // Harm: the organization's choice decides at a forge that is not its own.
    @Test
    void another_forge_is_chosen_by_its_address() throws Exception {
        final Path only = install("forge-a");
        settings = CENTRAL_SETTINGS + "  forge_adapter: forge-b\n";

        listing("https://other.example.org");

        assertThat(only).exists();
    }

    // Harm: an account that can write the settings chooses who gets the central token.
    @Test
    void settings_an_account_could_write_name_nobody() throws Exception {
        final ProjectFiles files =
                new ProjectFiles(directory, (int) Files.getAttribute(directory, "unix:uid"));
        final Path folder = Files.createDirectories(files.etc.resolve("organization"));
        for (final Path each : java.util.List.of(directory.resolve("etc"), files.etc, folder)) {
            Files.setAttribute(each, "unix:mode", 0755);
        }
        final Path file =
                Files.writeString(
                        folder.resolve("organization.yml"),
                        CENTRAL_SETTINGS + "  forge_adapter: forge-b\n");
        Files.setAttribute(file, "unix:mode", 0600);
        assertThat(HostForgeAdapters.settings(files)).contains("forge-b");

        Files.setAttribute(file, "unix:mode", 0666);

        assertThatThrownBy(() -> HostForgeAdapters.settings(files)).isInstanceOf(HostRefusal.class);
    }

    // Harm: a token goes to a forge under the user name of another adapter.
    @Test
    void each_forge_gets_the_user_name_its_own_adapter_declares() throws Exception {
        install("forge-a", "user-a");
        final Path started = install("forge-b", "user-b");
        settings = CENTRAL_SETTINGS + "  forge_adapter: forge-b\n";

        assertThat(adapters.tokenUser("forge-a")).isEqualTo("user-a");
        assertThat(adapters.tokenUserAt("https://forge.example.org")).isEqualTo("user-b");
        assertThat(started).as("a user name is read without starting the adapter").doesNotExist();
    }

    @Test
    void an_adapter_missing_or_naming_no_user_is_refused_with_its_package() throws Exception {
        assertThatThrownBy(() -> adapters.tokenUser("forge-a"))
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("install the package porelo-adapter-forge-a");
        install("forge-a");
        assertThatThrownBy(() -> adapters.tokenUser("forge-a"))
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("does not name the user")
                .hasMessageContaining("porelo-adapter-forge-a");
    }
}
