package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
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
    void onlyAnOfflineProjectThatNamesNoRuntimeItselfIsGivenGvisor() {
        assertThat(TaskRuntime.givesGvisor("offline", "")).as("offline").isTrue();
        assertThat(TaskRuntime.givesGvisor("guarded", "")).as("guarded").isFalse();
        assertThat(TaskRuntime.givesGvisor("online", "")).as("online").isFalse();
        assertThat(TaskRuntime.givesGvisor("offline", "  runtime: \"standard\"\n" + OWN_IMAGE))
                .as("the scenario's own runtime")
                .isFalse();
        assertThat(
                        TaskRuntime.givesGvisor(
                                "offline", OWN_IMAGE + "  run: |\n    runtime: a snippet's text\n"))
                .as("the word inside an image's snippet")
                .isTrue();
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
        final TaskRuntime runtime = new TaskRuntime(new World());

        assertThatThrownBy(
                        () ->
                                runtime.read(
                                        list(row("porelo-shop_fix", "shop", "standard")),
                                        Set.of("shop")))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-shop_fix")
                .hasMessageContaining("standard");
    }

    @Test
    void aTaskThatNeverSaidItsRuntimeFailsWithItsName() {
        final TaskRuntime runtime = new TaskRuntime(new World());
        runtime.read(list(row("porelo-shop_fix", "shop", null)), Set.of("shop"));

        assertThatThrownBy(runtime::requireGvisor)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("porelo-shop_fix");
    }

    @Test
    void aTaskSeenUnderGvisorPassesAlsoOnceItIsRemoved() {
        final TaskRuntime runtime = new TaskRuntime(new World());
        runtime.read(list(row("porelo-shop_fix", "shop", null)), Set.of("shop"));
        runtime.read(list(row("porelo-shop_fix", "shop", "gvisor")), Set.of("shop"));
        runtime.read(list(""), Set.of("shop"));

        assertThatCode(runtime::requireGvisor).doesNotThrowAnyException();
    }

    @Test
    void noTaskAndAnotherProjectsTaskFailNothing() {
        final TaskRuntime runtime = new TaskRuntime(new World());
        runtime.read(list(row("porelo-other_fix", "other", "standard")), Set.of("shop"));

        assertThatCode(runtime::requireGvisor).doesNotThrowAnyException();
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

    private static JsonAnswer list(String rows) {
        return Recorded.parsed("{\"tasks\":[" + rows + "]}");
    }

    private static String row(String name, String project, String runtime) {
        return "{\"name\":\""
                + name
                + "\",\"project\":\""
                + project
                + "\""
                + (runtime == null ? "" : ",\"runtime\":\"" + runtime + "\",\"lacks\":[]")
                + "}";
    }
}
