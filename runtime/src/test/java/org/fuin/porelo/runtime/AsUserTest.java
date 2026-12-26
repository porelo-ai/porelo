package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests what a container's root is given to run for each of the two users. */
class AsUserTest {

    @Test
    void rootRunsTheCommandItself() {
        assertThat(AsUser.of("root", List.of("echo", "marker"))).containsExactly("echo", "marker");
    }

    @Test
    void theAgentsWordsAreHandedOnOneByOneAndNeverPutIntoTheScript() {
        final String word = "a 'b' \"c\"\n$(echo d)";

        final List<String> command = AsUser.of("agent", List.of("echo", word));

        assertThat(command).startsWith("/bin/sh", "-c").endsWith("sh", "agent", "echo", word);
        assertThat(command.get(2))
                .isEqualTo(AsUser.of("agent", List.of("true")).get(2))
                .contains("--reuid=\"$user\" --regid=\"$user\" --init-groups --inh-caps=-all")
                .contains("--ambient-caps=-all --no-new-privs -- \"$@\"");
    }

    @Test
    void aUserTheContainerDoesNotHaveIsRefused() {
        for (final String user : List.of("", "0", "nobody", "agent2", "agent -x")) {
            assertThatThrownBy(() -> AsUser.of(user, List.of("true")))
                    .as("the user '%s'", user)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theStepAsRootRunsNoFunctionOfItsEnvironment(@TempDir final Path directory)
            throws Exception {
        // bash called sh, as Fedora has it, takes functions from variables of these names.
        final Path sh = Files.createSymbolicLink(directory.resolve("sh"), Path.of("/bin/bash"));
        final List<String> command = new ArrayList<>(AsUser.of("agent", List.of("true")));
        command.set(0, sh.toString());
        final Path ran = directory.resolve("ran");
        final ProcessBuilder builder =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(directory.resolve("said").toFile());
        for (final String name : List.of("read", "[", "echo")) {
            builder.environment()
                    .put("BASH_FUNC_" + name + "%%", "() { : > '" + ran + "'; return 1; }");
        }

        final Process process = builder.start();

        assertThat(process.waitFor(20, TimeUnit.SECONDS)).as("the script ends").isTrue();
        assertThat(ran).as("made by a function of the environment").doesNotExist();
        assertThat(process.exitValue()).as("nothing is started on this machine").isNotZero();
    }
}
