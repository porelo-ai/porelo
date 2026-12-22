package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ForgeServices;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A forge no installed adapter covers is asked of nothing, and says so. */
class ForgeServicesTest {

    private static final String TOKEN = "marker";

    @TempDir private Path dir;

    private PoreloContext machine() {
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    private PoreloContext machineWithRuntime(final Path runtime) {
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(
                        XdgPaths.of(
                                name -> "XDG_RUNTIME_DIR".equals(name) ? runtime.toString() : null,
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    /**
     * Installs an adapter that describes itself as the stub does, with the given address forms and
     * without the directory and administration services when asked; every start but its describe
     * leaves a marker file, so a test sees whether it was ever lent a token.
     */
    private Path install(final String name, final List<String> forms, final boolean directory)
            throws IOException {
        final Path answers = dir.resolve(name + "-answers.json");
        Files.writeString(answers, "{}");
        final AdapterDescription stub = new StubReader(answers).describe();
        final AdapterDescription described =
                new AdapterDescription(
                        name,
                        stub.services().stream()
                                .filter(
                                        each ->
                                                directory
                                                        || !List.of("directory", "admin")
                                                                .contains(each.name()))
                                .toList(),
                        forms);
        final Path folder =
                Files.createDirectories(machine().paths().adapterRoots().get(0).resolve(name));
        final Path marker = dir.resolve(name + ".started");
        final Path file = folder.resolve("adapter");
        Files.writeString(
                file,
                "#!/bin/sh\nif [ \"$1\" = describe ]; then cat <<'EOF'\n"
                        + Json.write(described.asMap())
                        + "\nEOF\nexit 0; fi\necho started > '"
                        + marker
                        + "'\nexit 1\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        return marker;
    }

    @Test
    void anAdapterAdvertisingAPathOfAnotherRepositoryIsNeverLentTheToken() throws IOException {
        final Path marker = install("pathy", List.of("https://forge.example.org/o/"), true);

        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(), ForgeAddress.of("https://forge.example.org/acme/org"), TOKEN);

        assertThat(directory.tokenAccount().state())
                .as("an adapter covering only /o/ covers nothing of acme/org, so none is asked")
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(marker)
                .as("the adapter was never started, so never lent the token")
                .doesNotExist();
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(), "git@forge.example.org:acme/org.git", TOKEN))
                .isInstanceOf(Refused.class);
        assertThat(marker).doesNotExist();
    }

    @Test
    void aMoreSpecificAdapterWithoutTheDirectoryIsARefusalNeverAFallbackToAWildcard()
            throws IOException {
        final Path specific =
                install("specific", List.of("https://forge.example.org/acme/"), false);
        final Path wild = install("wild", List.of("https://<host>/"), true);

        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(), ForgeAddress.of("https://forge.example.org/acme/org"), TOKEN);

        assertThat(directory.tokenAccount().state())
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(wild).as("the wildcard adapter is never lent the token").doesNotExist();
        assertThat(specific).doesNotExist();
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(), "git@forge.example.org:acme/org.git", TOKEN))
                .isInstanceOf(Refused.class);
        assertThat(wild).doesNotExist();
    }

    @Test
    void aRuntimeDirectoryThatCannotBeMadeIsNamedNeverReportedAsNoAdapterCovering()
            throws IOException {
        install("covering", List.of("https://forge.example.org/"), true);
        final Path blocker = Files.writeString(dir.resolve("blocker"), "file");
        final Path runtime = blocker.resolve("run");

        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machineWithRuntime(runtime),
                                        "git@forge.example.org:acme/org.git",
                                        TOKEN))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains(runtime.resolve("porelo").toString())
                                    .doesNotContain("no installed forge adapter covers")
                                    .doesNotContain(TOKEN);
                        });
    }

    @Test
    void readKeysOfAForgeNoAdapterCoversAreRefusedAndSayWhich() {
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(), "git@forge.example.org:acme/org.git", TOKEN))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains("no installed forge adapter covers forge.example.org")
                                    .doesNotContain(TOKEN);
                        });
    }

    @Test
    void aDirectoryOfAForgeNoAdapterCoversSaysNothingAndNeverCallsAnything() {
        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(), ForgeAddress.of("git@forge.example.org:acme/org.git"), TOKEN);

        assertThat(directory.tokenAccount().state())
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(directory.profile("alice")).isEmpty();
        assertThat(directory.signingKeys("alice")).isEmpty();
    }

    @Test
    void aForgeNotReachedSafelyIsRefusedBeforeAnyTokenIsLentAndTheTokenIsNotNamed() {
        assertThatThrownBy(
                        () -> ForgeServices.requireSecure(URI.create("http://forge.example.org")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not an https address of a forge")
                .hasMessageNotContaining(TOKEN);
        ForgeServices.requireSecure(URI.create("https://forge.example.org"));
        ForgeServices.requireSecure(URI.create("http://127.0.0.1:3000"));
        assertThatThrownBy(
                        () ->
                                ForgeServices.requireSecure(
                                        URI.create("https://user:pw@forge.example.org")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
