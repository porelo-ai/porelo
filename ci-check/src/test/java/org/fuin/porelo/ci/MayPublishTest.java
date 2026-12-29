package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Holds what a run must have passed before it sends anything. Harm guarded: the packages are built
 * beside the tests, so a commit whose tests or legs failed would otherwise be published.
 */
class MayPublishTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    private static final String MAIN = "refs/heads/main";

    private static final String TAG = "refs/tags/v1.2.3";

    /** What a push to main waits for. */
    private static final List<String> SNAPSHOT =
            List.of("build", "checks", "native-tests", "packages-arm64", "legs");

    /** What a release waits for beside that. */
    private static final List<String> RELEASE =
            List.of("build-arm64", "gvisor-legs", "client-macos", "client-windows");

    @TempDir private Path dir;

    @Test
    void aPushToMainWaitsForEachOfItsChecks() throws Exception {
        final Map<String, String> passed = passed(SNAPSHOT);

        assertThat(ask(passed, "", "push", MAIN, "", "").exit()).as("all passed").isZero();
        eachIsAskedFor(SNAPSHOT, passed, "push", MAIN);
    }

    @Test
    void aReleaseWaitsForMore() throws Exception {
        final Map<String, String> passed = passed(SNAPSHOT);
        passed.putAll(passed(RELEASE));

        assertThat(ask(passed, "", "push", TAG, "", "").exit()).as("all passed").isZero();
        eachIsAskedFor(SNAPSHOT, passed, "push", TAG);
        eachIsAskedFor(RELEASE, passed, "push", TAG);
    }

    @Test
    void legsTakenFromAProofNeedTheRunnersBinaries() throws Exception {
        final Map<String, String> passed = passed(SNAPSHOT);
        passed.put("legs", "skipped");
        passed.put("proven", "success");

        assertThat(ask(passed, "yes", "push", MAIN, "", "").exit())
                .as("a proof without the native build")
                .isNotZero();
        passed.put("native", "success");
        assertThat(ask(passed, "yes", "push", MAIN, "", "").exit()).as("a proof").isZero();
        assertThat(ask(passed, "no", "push", MAIN, "", "").exit())
                .as("skipped legs without a proof")
                .isNotZero();
    }

    @Test
    void publishingWithoutTestsIsAPersonsRequestOnMainAlone() throws Exception {
        final Map<String, String> built = passed(List.of("native", "packages-arm64"));

        assertThat(ask(built, "", "workflow_dispatch", MAIN, "true", "").exit()).isZero();
        assertThat(ask(built, "", "workflow_dispatch", MAIN, "false", "").exit()).isNotZero();
        built.put("native", "failure");
        assertThat(ask(built, "", "workflow_dispatch", MAIN, "true", "").output())
                .contains("native, which is: failure");
    }

    @ParameterizedTest
    @CsvSource({
        "push, refs/heads/topic",
        "push, refs/tags/other",
        "workflow_dispatch, refs/heads/topic",
        "workflow_dispatch, refs/tags/v1.2.3",
        "pull_request, refs/heads/main",
        "schedule, refs/heads/main",
    })
    void aRunFromAnywhereElsePublishesNothing(final String event, final String ref)
            throws Exception {
        final Map<String, String> passed = passed(SNAPSHOT);
        passed.putAll(passed(RELEASE));
        passed.put("native", "success");

        final Result result = ask(passed, "", event, ref, "true", "");

        assertThat(result.exit()).as(result.output()).isNotZero();
        assertThat(result.output()).contains("publishes nothing");
    }

    @Test
    void aForgeThatPublishesNoPackagesStillWaitsForTheTests() throws Exception {
        final List<String> asked = List.of("build", "checks", "native-tests");
        final Map<String, String> passed = passed(asked);

        assertThat(ask(passed, "", "push", MAIN, "", "false").exit()).isZero();
        assertThat(ask(passed, "", "push", MAIN, "", "").exit()).as("with packages").isNotZero();
        passed.put("checks", "failure");
        assertThat(ask(passed, "", "push", MAIN, "", "false").exit()).isNotZero();
    }

    @Test
    void resultsThatCannotBeReadPublishNothing() throws Exception {
        assertThat(run("not json", "push", MAIN, "", "").exit()).isNotZero();
        assertThat(run("", "push", MAIN, "", "").exit()).isNotZero();
    }

    @Test
    void aPartThatStaysRedRefusesThoughAnotherWasRepeated() throws Exception {
        final String first = job("Unit tests - part 1", "failure", 1);
        final String second = job("Unit tests - part 2", "failure", 1);
        final String repeated = job("Unit tests - part 1", "success", 2);

        final Result one = parts(first + second + repeated);
        assertThat(one.exit()).as(one.output()).isNotZero();
        assertThat(one.output()).contains("part 2, which is: failure").doesNotContain("part 1");
        assertThat(
                        parts(first + second + repeated + job("Unit tests - part 2", "success", 3))
                                .exit())
                .as("both repeated")
                .isZero();
    }

    @Test
    void aRedPartOnArm64RefusesAReleaseAlone() throws Exception {
        final String jobs =
                job("Unit tests - part 1", "success", 1)
                        + job("Unit tests on arm64 - part 1", "failure", 1)
                        + job("Unit tests on arm64 - part 2", "success", 2);

        assertThat(parts(jobs, "refs/tags/v1.0.0").exit()).as("a release").isNotZero();
        assertThat(parts(jobs, "refs/heads/main").exit()).as("a snapshot").isZero();
    }

    @Test
    void aPartNotRunToItsEndRefuses() throws Exception {
        final String passed = job("Leg - ubuntu", "success", 1);

        assertThat(parts(passed + job("Leg - fedora", "cancelled", 1)).exit()).isNotZero();
        assertThat(parts(passed + "{\"name\":\"Leg - fedora\",\"conclusion\":null}\n").exit())
                .isNotZero();
        assertThat(parts(passed + job("gVisor leg", "skipped", 1)).exit())
                .as("a job this run does not need")
                .isZero();
    }

    @Test
    void aListWithoutAnyPartRefuses() throws Exception {
        assertThat(parts("").exit()).isNotZero();
        assertThat(parts(job("Every check passed", "success", 1)).exit()).isNotZero();
        assertThat(parts("not json").exit()).isNotZero();
    }

    private static String job(final String name, final String conclusion, final int attempt) {
        return "{\"name\":\"%s\",\"conclusion\":\"%s\",\"run_attempt\":%d}\n"
                .formatted(name, conclusion, attempt);
    }

    private Result parts(final String jobs) throws IOException, InterruptedException {
        return parts(jobs, "refs/heads/main");
    }

    private Result parts(final String jobs, final String ref)
            throws IOException, InterruptedException {
        return bash("parts_passed \"$REF\" <<<\"$JOBS\"", Map.of("JOBS", jobs, "REF", ref));
    }

    private void eachIsAskedFor(
            final List<String> jobs,
            final Map<String, String> passed,
            final String event,
            final String ref)
            throws Exception {
        for (final String each : jobs) {
            for (final String result : List.of("failure", "cancelled", "skipped")) {
                final Map<String, String> red = new TreeMap<>(passed);
                red.put(each, result);
                final Result answer = ask(red, "", event, ref, "", "");
                assertThat(answer.exit()).as("%s is %s", each, result).isNotZero();
                assertThat(answer.output()).contains(each + ", which is: " + result);
            }
            final Map<String, String> missing = new TreeMap<>(passed);
            missing.remove(each);
            assertThat(ask(missing, "", event, ref, "", "").exit())
                    .as("%s is not waited for", each)
                    .isNotZero();
        }
    }

    private static Map<String, String> passed(final List<String> jobs) {
        final Map<String, String> passed = new TreeMap<>();
        jobs.forEach(each -> passed.put(each, "success"));
        return passed;
    }

    private Result ask(
            final Map<String, String> results,
            final String proven,
            final String event,
            final String ref,
            final String only,
            final String publishes)
            throws Exception {
        final String needs =
                results.entrySet().stream()
                        .map(
                                each ->
                                        "\"%s\":{\"result\":\"%s\",\"outputs\":{\"proven\":\"%s\"}}"
                                                .formatted(each.getKey(), each.getValue(), proven))
                        .collect(Collectors.joining(",", "{", "}"));
        return run(needs, event, ref, only, publishes);
    }

    /** Asks as the workflow does: every value through the environment, under {@code set -eu}. */
    private Result run(
            final String needs,
            final String event,
            final String ref,
            final String only,
            final String publishes)
            throws IOException, InterruptedException {
        return bash(
                "may_publish \"$NEEDS\" \"$EVENT\" \"$REF\" \"$ONLY\" \"$PUBLISHES\"",
                Map.of(
                        "NEEDS", needs,
                        "EVENT", event,
                        "REF", ref,
                        "ONLY", only,
                        "PUBLISHES", publishes));
    }

    private Result bash(final String call, final Map<String, String> environment)
            throws IOException, InterruptedException {
        final Path out = dir.resolve("out");
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                "--noprofile",
                                "--norc",
                                "-euc",
                                ". .github/scripts/may-publish.sh\n" + call)
                        .directory(ROOT.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile());
        builder.environment().putAll(environment);
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the answer came").isTrue();
        return new Result(process.exitValue(), Files.readString(out));
    }

    private record Result(int exit, String output) {}
}
