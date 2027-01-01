package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/**
 * Tests for {@link TaskRuntime}. Harm: a run meant to prove gVisor passes on tasks that ran on the
 * machine's own kernel.
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class TaskRuntimeTest {

    private static final String OWN_IMAGE = "image:\n  from: \"ubuntu:24.04\"\n";

    @TempDir private Path home;

    private String before;

    @BeforeEach
    void remember() {
        before = System.getProperty(TaskRuntime.PROPERTY);
        System.clearProperty(TaskRuntime.PROPERTY);
    }

    @AfterEach
    void putBack() {
        if (before == null) {
            System.clearProperty(TaskRuntime.PROPERTY);
        } else {
            System.setProperty(TaskRuntime.PROPERTY, before);
        }
    }

    @Test
    void theRunAsksForGvisorOnlyWhenThePropertySaysSo() {
        assertThat(TaskRuntime.gvisor()).as("without the property").isFalse();
        System.setProperty(TaskRuntime.PROPERTY, "");
        assertThat(TaskRuntime.gvisor()).as("with the pom's empty default").isFalse();
        System.setProperty(TaskRuntime.PROPERTY, "gvisor");
        assertThat(TaskRuntime.gvisor()).as("with gvisor").isTrue();
    }

    @Test
    void anotherValueIsRefusedRatherThanRunOnTheMachinesKernel() {
        System.setProperty(TaskRuntime.PROPERTY, "runsc");

        assertThatThrownBy(TaskRuntime::gvisor)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("runsc");
    }

    @Test
    void onlyAProjectWhoseOwnYamlNamesARuntimeIsLeftAsItIs() {
        assertThat(TaskRuntime.namedIn("")).as("no YAML").isFalse();
        assertThat(TaskRuntime.namedIn("  runtime: \"standard\"\n" + OWN_IMAGE))
                .as("the scenario's own runtime")
                .isTrue();
        assertThat(TaskRuntime.namedIn(OWN_IMAGE + "  run: |\n    runtime: a snippet's text\n"))
                .as("the word inside an image's snippet")
                .isFalse();
    }

    @Test
    void aScriptThatWritesAProjectsFileItselfGetsTheRunsRuntime() throws Exception {
        final String script = "echo 'project:'; project_runtime; echo 'image:'";
        assertThat(new LocalScript(home).run(ScriptFunctions.with(script)).out())
                .as("a run that asks for none")
                .isEqualTo("project:\nimage:\n");

        System.setProperty(TaskRuntime.PROPERTY, "gvisor");

        assertThat(new LocalScript(home).run(ScriptFunctions.with(script)).out())
                .isEqualTo("project:\n  runtime: gvisor\nimage:\n");
        assertThat(ScriptFunctions.with("echo marker")).isEqualTo("echo marker");
    }

    @Test
    void theProjectFileAsksForGvisorInsideItsProjectBlock() throws Exception {
        assertThat(written(true))
                .isEqualTo(
                        "project:\n  name: \"shop\"\n  security_class: \"offline\"\n"
                                + "  runtime: gvisor\n"
                                + OWN_IMAGE);
    }

    @Test
    void withoutGvisorTheProjectFileIsAsItWas() throws Exception {
        assertThat(written(false))
                .isEqualTo(
                        "project:\n  name: \"shop\"\n  security_class: \"offline\"\n" + OWN_IMAGE);
    }

    @Test
    void aTaskUnderAnotherRuntimeFailsWithItsName() {
        final Map<String, String> found =
                TaskRuntime.read("a1 porelo-shop_fix runsc\nb2 porelo-own_probe /usr/bin/crun\n");

        assertThatThrownBy(() -> TaskRuntime.requireGvisor(found, Set.of("shop")))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-own_probe")
                .hasMessageContaining("crun");
    }

    @Test
    void aTaskWhoseRuntimePodmanDoesNotNameFails() {
        final Map<String, String> found = TaskRuntime.read("a1 porelo-shop_fix \n");

        assertThatThrownBy(() -> TaskRuntime.requireGvisor(found, Set.of()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-shop_fix");
    }

    @Test
    void tasksUnderGvisorAndThoseOfAProjectThatNamesItsRuntimePass() {
        final Map<String, String> found =
                TaskRuntime.read("a1 porelo-shop_fix runsc\nb2 porelo-own_probe crun\n");

        assertThatCode(() -> TaskRuntime.requireGvisor(found, Set.of("own")))
                .doesNotThrowAnyException();
    }

    /** The project file the step's own command writes, in a home of the test's own. */
    private String written(boolean gvisor) throws Exception {
        final Path project = Files.createDirectories(home.resolve("shop"));
        final var output =
                new LocalScript(home)
                        .run(TerminalSteps.projectFile("shop", "offline", gvisor, null, ""));
        assertThat(output.status()).as(output.all()).isZero();
        return Files.readString(project.resolve("project.yml"));
    }
}
