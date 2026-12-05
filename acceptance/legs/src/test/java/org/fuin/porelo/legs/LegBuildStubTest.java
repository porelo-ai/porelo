package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegBuildStubTest {

    @TempDir Path dir;

    @Test
    void buildsWithTheTreesOwnScriptAndHandsItTheRunNumber() throws Exception {
        final Path tree = Files.createDirectories(dir.resolve("tree"));
        Files.createDirectories(tree.resolve("ci"));
        Files.writeString(tree.resolve(Leg.BUILD_SCRIPT), "echo built with run \"${1:-none}\"\n");
        final String build = Leg.build("17", "271");

        assertThat(build).contains("GITHUB_RUN_ID=17 ").endsWith("sh " + Leg.BUILD_SCRIPT + " 271");
        assertThat(sh(tree, build.substring(build.indexOf("&&") + 3)))
                .isEqualTo("built with run 271");
        assertThat(Leg.build(null, null)).endsWith("sh " + Leg.BUILD_SCRIPT);
    }

    @Test
    void installsTheStubReaderUnderTheNameTheSuitesProjectsGiveItAndNothingWhenNoneWasBuilt()
            throws Exception {
        final Path home = Files.createDirectories(dir.resolve("home"));
        final Path binary = dir.resolve("porelo-build-stub");

        assertThat(sh(home, Leg.installBuildStub(binary.toString()) + " && echo done"))
                .isEqualTo("done");
        assertThat(home.resolve(".local/share/porelo/adapters/stub-forge"))
                .as("nothing built, nothing installed")
                .doesNotExist();

        Files.writeString(binary, "#!/bin/sh\n");
        Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwx------"));
        sh(home, Leg.installBuildStub(binary.toString()));
        assertThat(home.resolve(".local/share/porelo/adapters/stub-forge/adapter")).isExecutable();
    }

    @Test
    void installsTheStubReaderThatArrivedWithoutItsExecuteBit() throws Exception {

        // An upload over SCP arrives as rw-r--r--: the check for an executable file found none,
        // installed nothing and said nothing, and a fresh account's builds scenario failed on a
        // reader that was never there.
        final Path home = Files.createDirectories(dir.resolve("home"));
        final Path binary = dir.resolve("porelo-build-stub");
        Files.writeString(binary, "#!/bin/sh\n");
        Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rw-r--r--"));

        sh(home, Leg.installBuildStub(binary.toString()));

        assertThat(home.resolve(".local/share/porelo/adapters/stub-forge/adapter")).isExecutable();
    }

    @Test
    void installsTheEcosystemStubEvenWhenAnUploadDroppedItsExecuteBit() throws Exception {
        final Path home = Files.createDirectories(dir.resolve("home"));
        final Path binary = dir.resolve("porelo-ecosystem-stub");
        sh(home, Leg.installEcosystemStub(binary.toString()));
        assertThat(home.resolve(".local/share/porelo/adapters/stub-ecosystem"))
                .as("an absent build installs nothing")
                .doesNotExist();
        Files.writeString(binary, "an uploaded plugin");
        sh(home, Leg.installEcosystemStub(binary.toString()));
        assertThat(home.resolve(".local/share/porelo/adapters/stub-ecosystem/adapter"))
                .as("install supplies the execute bit and preserves the plugin")
                .isExecutable()
                .hasContent("an uploaded plugin");
    }

    private String sh(final Path home, final String command)
            throws IOException, InterruptedException {
        final ProcessBuilder builder =
                new ProcessBuilder("sh", "-c", command)
                        .directory(home.toFile())
                        .redirectErrorStream(true);
        builder.environment().put("HOME", home.toString());
        builder.environment().put("XDG_DATA_HOME", home.resolve(".local/share").toString());
        final Process process = builder.start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(process.waitFor()).as(out).isZero();
        return out;
    }
}
