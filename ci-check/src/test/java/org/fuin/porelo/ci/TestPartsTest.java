package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prevents a green push that never runs a module or App test, and duplicate execution that consumes
 * the time the parts save. Reads the reactor and the part plan, never a workflow.
 */
class TestPartsTest {

    private static final Path SCRIPT =
            Path.of("src/test/java/org/fuin/porelo/ci/UnitTestParts.java").toAbsolutePath();

    private static final String PLAN =
            """
            # Fixture assignments
            1 module .
            2 module module
            3 module apps/app
            app 3 4 5
            4 class example.PinnedTest
            """;

    @TempDir Path directory;

    @Test
    void everyReactorModuleAndAppClassRunsInExactlyOnePart() throws Exception {
        final Answer answer = run("check");

        assertThat(answer.code()).as(answer.text()).isZero();
        assertThat(answer.text())
                .contains("reactor modules and", "App test classes each in exactly one of 5 parts");
    }

    @Test
    void aNewReactorModuleCannotRunNowhere() throws Exception {
        fixture(PLAN.replace("2 module module", "2 module ."));

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("module module: 0 parts");
    }

    @Test
    void aModuleCannotRunInTwoParts() throws Exception {
        fixture(PLAN + "1 module module\n");

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("module module: 2 parts");
    }

    @Test
    void anAppClassAssignedOutsideTheAppPartsCannotRunNowhere() throws Exception {
        fixture(PLAN.replace("4 class", "1 class"));

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("App class example.PinnedTest: 0 parts");
    }

    @Test
    void anAppClassCannotRunInTwoParts() throws Exception {
        fixture(PLAN + "5 class example.PinnedTest\n");

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("App class example.PinnedTest: 2 parts");
    }

    @Test
    void theNumberOfPartsMustMatchTheirList() throws Exception {
        fixture(PLAN.replace("2 module module", ""));

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("part count and part list differ");
    }

    @Test
    void repeatedPartIdsAreRefused() throws Exception {
        fixture(PLAN.replace("app 3 4 5", "app 3 4 4 5"));

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("App parts repeat");
    }

    @Test
    void aStaleFixedClassAssignmentIsRefused() throws Exception {
        fixture(PLAN);
        Files.delete(directory.resolve("apps/app/src/test/java/example/PinnedTest.java"));

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("fixed App class does not exist: example.PinnedTest");
    }

    @Test
    void newAppClassesNeedNoPlanEditAndNestedTestsFollowTheirEnclosingClass() throws Exception {
        fixture(PLAN);
        Files.writeString(
                directory.resolve("apps/app/src/test/java/example/NewTest.java"),
                "class NewTest { @Nested class Cases { @Test void works() {} } }\n");

        final Answer answer = fixtureRun("prepare");

        assertThat(answer.code()).as(answer.text()).isZero();
        final List<String> all = new ArrayList<>();
        for (final int part : List.of(3, 4, 5)) {
            all.addAll(
                    Files.readAllLines(
                            directory.resolve("target/test-parts/" + part + ".includes")));
        }
        assertThat(all)
                .containsExactlyInAnyOrder(
                        "example/PinnedTest.java",
                        "example/ExampleTest.java",
                        "example/NewTest.java",
                        "example/EmptyTest.java",
                        "example/ThirdTest.java");
        assertThat(Files.readString(directory.resolve("target/test-parts/4.includes")))
                .contains("example/PinnedTest.java");
        assertThat(Files.readString(directory.resolve("target/test-parts/3.includes")))
                .contains("example/EmptyTest.java");
        assertThat(Files.readString(directory.resolve("target/test-parts/5.includes")))
                .contains("example/ThirdTest.java");
        final String before = Files.readString(directory.resolve("target/test-parts/3.includes"));
        assertThat(fixtureRun("prepare").code()).isZero();
        assertThat(Files.readString(directory.resolve("target/test-parts/3.includes")))
                .isEqualTo(before);
    }

    @Test
    void anEmptyAppPartCannotFallBackToSurefireDefaults() throws Exception {
        fixture(PLAN);
        Files.delete(directory.resolve("apps/app/src/test/java/example/ThirdTest.java"));

        final Answer answer = fixtureRun("prepare");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("App part 5 has no classes");
        assertThat(directory.resolve("target/test-parts/5.includes")).doesNotExist();
    }

    @Test
    void aModuleAddedByTheToolsProfileNeedsAnOwner() throws Exception {
        fixture(PLAN);
        writePom(
                directory,
                "<modules><module>module</module><module>apps/app</module></modules>"
                        + "<profiles><profile><id>tools</id><modules><module>helper</module>"
                        + "</modules></profile></profiles>");
        writePom(directory.resolve("helper"), "");

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("module helper: 0 parts");
    }

    @Test
    void aPomWithADoctypeIsRefused() throws Exception {
        fixture(PLAN);
        Files.writeString(
                directory.resolve("module/pom.xml"),
                "<!DOCTYPE project [<!ELEMENT project ANY>]><project/>");

        final Answer answer = fixtureRun("check");

        assertThat(answer.code()).isNotZero();
        assertThat(answer.text()).contains("disallow-doctype-decl");
    }

    @Test
    void moduleCommandsSelectOnlyTheirPart() throws Exception {
        fixture(PLAN);

        assertThat(fixtureRun("modules", "1").text().strip()).isEqualTo(".");
        assertThat(fixtureRun("modules", "2").text().strip()).isEqualTo("module");
        for (final int part : List.of(3, 4, 5)) {
            assertThat(fixtureRun("modules", String.valueOf(part)).text().strip())
                    .isEqualTo("apps/app");
        }
    }

    private void fixture(final String plan) throws IOException {
        writePom(directory, "<modules><module>module</module><module>apps/app</module></modules>");
        writePom(directory.resolve("module"), "");
        writePom(directory.resolve("apps/app"), "");
        final Path sources =
                Files.createDirectories(directory.resolve("apps/app/src/test/java/example"));
        Files.writeString(sources.resolve("PinnedTest.java"), "class PinnedTest {}\n");
        Files.writeString(sources.resolve("ExampleTest.java"), "class ExampleTest {}\n");
        Files.writeString(sources.resolve("EmptyTest.java"), "class EmptyTest {}\n");
        Files.writeString(sources.resolve("ThirdTest.java"), "class ThirdTest {}\n");
        Files.writeString(directory.resolve("test-parts"), plan);
    }

    private static void writePom(final Path module, final String children) throws IOException {
        Files.createDirectories(module);
        Files.writeString(
                module.resolve("pom.xml"),
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">" + children + "</project>");
    }

    private Answer fixtureRun(final String... arguments) throws Exception {
        final List<String> command = new ArrayList<>(List.of(arguments));
        command.addAll(
                List.of(
                        "--root",
                        directory.toString(),
                        "--plan",
                        directory.resolve("test-parts").toString()));
        return run(command.toArray(String[]::new));
    }

    private Answer run(final String... arguments) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                                SCRIPT.toString()));
        command.addAll(List.of(arguments));
        final Path output = Files.createTempFile(directory, "parts-", ".log");
        final Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile())
                        .start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the part check did not end");
        }
        return new Answer(process.exitValue(), Files.readString(output));
    }

    private record Answer(int code, String text) {}
}
