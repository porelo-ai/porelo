package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/**
 * Tests that every {@code podman exec} that can carry a credential names a task by the container id
 * Porelo recorded, never by a process id and never by its name, where tasks are recognized as every
 * context the command line and the daemon build does; and that without recognition, as only a
 * test's own context has it, the name is what is named.
 */
class PodmanExecTargetTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String ID = "a1b2c3";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** The arguments of each exec that can carry a credential, for one runtime. */
    private static List<List<String>> carrying(final Podman podman) {
        final PodmanCommands commands = (PodmanCommands) podman.commands();
        final PodmanFiles files = (PodmanFiles) podman.files();
        return List.of(
                // A token written as a file, over standard input.
                files.writeFileArguments(TASK, "/run/porelo/token"),
                // An agent's start, its environment named.
                commands.executeArguments(TASK, Map.of("TOKEN", "x"), List.of("echo", "marker")),
                // Root's command with its input, as a credential's trust is handed in.
                commands.asRootWithInputArguments(TASK, List.of("echo", "marker")));
    }

    @Test
    void aRecognizedTaskIsNamedByItsRecordedIdInEveryExecThatCarriesACredential() {
        assertThat(carrying(new Podman(runner).recognizing(Map.of(TASK, ID)::get)))
                .allSatisfy(
                        arguments ->
                                assertThat(arguments)
                                        .as("%s", arguments)
                                        .contains(ID)
                                        .doesNotContain(TASK));
    }

    @Test
    void withoutRecognitionTheNameItselfIsNamed() {
        // Only a context a test builds itself has no recorded ids: the runtime falls back to the
        // name then, which no production context does.
        assertThat(carrying(new Podman(runner)))
                .allSatisfy(
                        arguments ->
                                assertThat(arguments)
                                        .as("%s", arguments)
                                        .contains(TASK)
                                        .doesNotContain(ID));
    }
}
