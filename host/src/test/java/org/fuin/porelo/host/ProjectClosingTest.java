package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.host.ProjectFixture.Answer;
import org.fuin.porelo.host.ProjectFixture.Reply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A finished repository is deleted only while no member's push can reach it unseen. */
class ProjectClosingTest {
    private static final String WORK = "b".repeat(40);

    @TempDir Path root;
    private ProjectFixture host;

    /** What members pushed that the forge took, by repository. */
    private final Map<String, String> arrived = new HashMap<>();

    /** How often each repository's commits were listed. */
    private final Map<String, Integer> looks = new HashMap<>();

    /** What happens right after a repository's commits were listed, with the count of it. */
    private BiConsumer<String, Integer> afterLook = (name, count) -> {};

    /** What the forge's container answers to the look for running pushes. */
    private java.util.function.Supplier<HostPrograms.Result> running =
            () -> new HostPrograms.Result(0, "none\n");

    /** A run that ends where it stands, as a kill ends it. */
    private static final class Killed extends Error {
        private static final long serialVersionUID = 1L;
    }

    @BeforeEach
    void start() throws Exception {
        host = new ProjectFixture(root);
        host.add();
        host.readKeys();
        host.program = this::program;
        host.clear();
    }

    private HostPrograms.Result program(List<String> argv) {
        if (argv.stream().anyMatch(argument -> argument.contains("receive-pack"))) {
            return running.get();
        }
        if (!argv.contains("podman") && !argv.contains("/usr/bin/podman")
                || !argv.contains("rev-list")) {
            return null;
        }
        final String directory =
                argv.stream()
                        .filter(each -> each.startsWith("--git-dir="))
                        .findFirst()
                        .orElseThrow();
        final String name =
                directory.substring(directory.lastIndexOf('/') + 1).replaceFirst("\\.git$", "");
        final String listed = host.localCommits + arrived.getOrDefault(name, "");
        afterLook.accept(name, looks.merge(name, 1, Integer::sum));
        return new HostPrograms.Result(0, listed);
    }

    /** More repositories of project alpha, each with its confirmed read key. */
    private void alsoCarried(String... names) throws IOException {
        final List<Object> entries =
                new ArrayList<>((List<?>) HostJson.parse(Files.readString(host.manifest())));
        for (String name : names) {
            entries.add(
                    ProjectRecords.object(
                            "name",
                            name,
                            "address",
                            "https://forge.example.org/acme/" + name + ".git",
                            "key_id",
                            1L,
                            "title",
                            "porelo host build-host project alpha"));
            final Path key = host.manifest().resolveSibling(name);
            Files.writeString(key, "fixture private material");
            ProjectFixture.mode(key, 0600);
            Files.writeString(Path.of(key + ".pub"), ProjectFixture.KEY + "\n");
            ProjectFixture.mode(Path.of(key + ".pub"), 0600);
            host.repositories.put("alpha/" + name, new LinkedHashMap<>(Map.of("name", name)));
        }
        Files.writeString(host.manifest(), Json.write(entries));
    }

    /** A member's push, which an archived repository refuses and one that is gone cannot take. */
    private void push(String name) {
        final var repository = host.repositories.get("alpha/" + name);
        if (repository != null && !Boolean.TRUE.equals(repository.get("archived"))) {
            arrived.put(name, WORK + "\n");
        }
    }

    private Answer run(String verb) {
        return verb.equals("remove")
                ? host.runInput("remove", ProjectFixture.CENTRAL_TOKEN + "\n", "alpha")
                : host.off(null);
    }

    private boolean closed(String name) {
        return Boolean.TRUE.equals(host.repositories.get("alpha/" + name).get("archived"));
    }

    private Path closing(String name) {
        return host.manifest().resolveSibling(".closed-" + name);
    }

    private void refused(Answer answer, int code, String message) {
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        assertThat(answer.err()).contains(message);
    }

    private void openAsBefore(String name) {
        assertThat(host.repositories).as("the repository stays").containsKey("alpha/" + name);
        assertThat(closed(name)).as("%s takes pushes again", name).isFalse();
        assertThat(closing(name)).as("nothing says it is closed").doesNotExist();
    }

    // Harm: a member is told a push arrived, and the repository with its commits is deleted.
    @ParameterizedTest
    @CsvSource({"take-off,1", "take-off,2", "remove,1", "remove,2"})
    void aPushBetweenTheLookAndTheDeletionIsRefusedAndNotLost(String verb, int look) {
        final List<String> tried = new ArrayList<>();
        afterLook =
                (name, count) -> {
                    if (count == look) {
                        tried.add(name);
                        push(name);
                    }
                };
        final Answer answer = run(verb);
        assertThat(tried).as("a member pushed right after a look").containsExactly("code");
        if (arrived.isEmpty()) {
            assertThat(answer.code()).as(answer.err()).isZero();
            assertThat(host.repositories).doesNotContainKey("alpha/code");
        } else {
            refused(answer, 65, "unpushed");
            openAsBefore("code");
        }
        assertThat(arrived.isEmpty())
                .as("the forge takes a push until the repository is closed, and none after")
                .isEqualTo(look == 2);
    }

    // Harm: a push that began before the closing ends after the look and is deleted.
    @ParameterizedTest
    @ValueSource(strings = {"take-off", "remove"})
    void aPushThatBeganBeforeTheClosingIsWaitedFor(String verb) {
        final List<Boolean> asked = new ArrayList<>();
        running =
                () -> {
                    asked.add(closed("code"));
                    if (asked.size() < 3) {
                        return new HostPrograms.Result(0, "running\n");
                    }
                    // The forge lets a push end that it let in before.
                    arrived.put("code", WORK + "\n");
                    return new HostPrograms.Result(0, "none\n");
                };
        refused(run(verb), 65, "unpushed");
        assertThat(asked)
                .as("looked for only once it is closed, and once more after the first none")
                .containsExactly(true, true, true, true);
        openAsBefore("code");
    }

    // Harm: a repository is deleted although nobody knows whether a push into it still runs.
    @ParameterizedTest
    @CsvSource({"take-off,1,none", "take-off,0,''", "remove,0,sh: not found"})
    void aLookThatFailsDeletesNothing(String verb, int exit, String output) {
        running = () -> new HostPrograms.Result(exit, output);
        refused(run(verb), 69, "alpha/code");
        openAsBefore("code");
    }

    // Harm: one repository of a project that stays takes no push any more.
    @Test
    void aRemovalRefusedAtTheThirdRepositoryOpensTheOthersAgain() throws Exception {
        alsoCarried("two", "three");
        host.replies.put("PATCH /repos/alpha/three", new Reply(503, Map.of()));
        final List<String> shut = new ArrayList<>();
        running =
                () -> {
                    for (String name : List.of("code", "two")) {
                        if (closed(name) && !shut.contains(name)) shut.add(name);
                    }
                    return new HostPrograms.Result(0, "none\n");
                };
        final Answer answer = run("remove");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(shut).as("the first two were closed").containsExactly("code", "two");
        for (String name : List.of("code", "two")) {
            openAsBefore(name);
        }
        assertThat(host.repositories).containsKey("alpha/three");
    }

    // Harm: work that reaches the third repository while the first two close goes with the project.
    @Test
    void aRemovalComparesEveryRepositoryOnceAllAreClosed() throws Exception {
        alsoCarried("two", "three");
        afterLook =
                (name, count) -> {
                    if (name.equals("three") && count == 1) push(name);
                };
        refused(run("remove"), 65, "unpushed commits in three");
        for (String name : List.of("code", "two", "three")) {
            openAsBefore(name);
        }
    }

    // Harm: a removal by hand, which gathers the pushes itself, loses a push as well.
    @Test
    void aRemovalThatGathersItsPushesClosesBeforeItChecks() throws Exception {
        for (String name : List.of("repositories.json", "code", "code.pub")) {
            Files.delete(host.manifest().resolveSibling(name));
        }
        final List<Boolean> checked = new ArrayList<>();
        host.program =
                argv -> {
                    if (argv.contains("check-central")) checked.add(closed("code"));
                    return program(argv);
                };
        host.pushFailure = 65;
        refused(run("remove"), 65, "has unpushed or unverifiable commits");
        assertThat(checked).as("closed when central is compared").containsExactly(true);
        openAsBefore("code");
        host.pushFailure = 0;
        final Answer answer = run("remove");
        assertThat(answer.code()).as(answer.err()).isZero();
    }

    // Harm: what an administrator archived takes pushes after a run that changed nothing.
    @ParameterizedTest
    @ValueSource(strings = {"take-off", "remove"})
    void whatAnAdministratorArchivedStaysArchived(String verb) {
        host.repositories.get("alpha/code").put("archived", true);
        afterLook =
                (name, count) -> {
                    if (count == 1) arrived.put(name, WORK + "\n");
                };
        refused(run(verb), 65, "unpushed");
        assertThat(closed("code")).as("still archived").isTrue();
        assertThat(closing("code")).doesNotExist();
        host.centralCommits += WORK + "\n";
        final Answer answer = run(verb);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(host.repositories).doesNotContainKey("alpha/code");
    }

    private void killedBeforeTheDeletion(String verb) {
        host.beforeCall =
                call -> {
                    if (call.method().equals("DELETE")) throw new Killed();
                };
        assertThatThrownBy(() -> run(verb)).isInstanceOf(Killed.class);
        host.beforeCall = call -> {};
        assertThat(closed("code")).as("the killed run left it closed").isTrue();
        assertThat(closing("code")).as("and written down that it did").exists();
    }

    // Harm: a run that was killed leaves a repository no member can push to, for good.
    @ParameterizedTest
    @CsvSource({"take-off,take-off", "take-off,remove", "remove,take-off", "remove,remove"})
    void theNextRunOpensOrFinishesWhatAKilledOneClosed(String killed, String next) {
        killedBeforeTheDeletion(killed);
        host.localCommits += WORK + "\n";
        refused(run(next), 65, "unpushed");
        openAsBefore("code");
        host.localCommits = host.centralCommits;
        killedBeforeTheDeletion(killed);
        final Answer answer = run(next);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(host.repositories).doesNotContainKey("alpha/code");
        assertThat(closing("code")).doesNotExist();
    }

    // Harm: a deletion the forge refuses leaves the repository closed.
    @ParameterizedTest
    @ValueSource(strings = {"take-off", "remove"})
    void aDeletionTheForgeRefusesOpensTheRepositoryAgain(String verb) {
        host.replies.put("DELETE /repos/alpha/code", new Reply(503, Map.of()));
        refused(run(verb), 69, "HTTP 503");
        openAsBefore("code");
    }

    // Harm: the time of a follow runs out while a repository is closed, and it stays closed.
    @ParameterizedTest
    @ValueSource(strings = {"take-off", "remove"})
    void aRepositoryIsOpenedAgainAfterTheCallersTimeRanOut(String verb) {
        final java.time.Instant end = java.time.Instant.EPOCH.plusSeconds(60);
        final var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.EPOCH);
        host.runtime =
                host.runtime.until(
                        new java.time.Clock() {
                            @Override
                            public java.time.ZoneId getZone() {
                                return java.time.ZoneOffset.UTC;
                            }

                            @Override
                            public java.time.Clock withZone(java.time.ZoneId zone) {
                                return this;
                            }

                            @Override
                            public java.time.Instant instant() {
                                return now.get();
                            }
                        },
                        end);
        final List<Boolean> asked = new ArrayList<>();
        running =
                () -> {
                    asked.add(closed("code"));
                    now.set(end);
                    return new HostPrograms.Result(0, "none\n");
                };
        refused(run(verb), 69, "alpha/code");
        assertThat(asked).as("closed when the time ran out").containsExactly(true);
        openAsBefore("code");
    }

    // Harm: a member who holds a push open stops the host, or loses it when the host gives up.
    @Test
    void aPushThatDoesNotEndKeepsTheRepositoryAfterTheTimeLimit() throws Exception {
        final var time = new java.util.concurrent.atomic.AtomicLong();
        final var closing =
                new ProjectClosing(
                        host.files,
                        host.runtime,
                        time::get,
                        () -> time.addAndGet(java.time.Duration.ofSeconds(1).toNanos()));
        running = () -> new HostPrograms.Result(0, "running\n");
        final Path conf = host.records.conf();
        try (var session = host.runtime.projectSession(host.records.values(conf, 69), conf)) {
            assertThatThrownBy(() -> closing.close(session.forge(), "forge", "alpha", "code"))
                    .isInstanceOf(HostRefusal.class)
                    .hasMessageContaining("a push into alpha/code still runs after 60 seconds");
        }
        assertThat(time.get()).isEqualTo(java.time.Duration.ofSeconds(60).toNanos());
        closing.open("alpha", "code");
        openAsBefore("code");
    }

    // Harm: nobody learns that members cannot push, or which commits are not at central.
    @Test
    void aFailedOpeningIsSaidBesideTheCauseAndMadeUpForByTheNextRun() {
        afterLook =
                (name, count) -> {
                    if (count == 1) push(name);
                    else host.replies.put("PATCH /repos/alpha/code", new Reply(503, Map.of()));
                };
        refused(run("take-off"), 65, "unpushed commits in code; alpha/code stays closed");
        assertThat(closing("code")).as("the next run knows of it").exists();
        host.replies.clear();
        afterLook = (name, count) -> {};
        refused(run("take-off"), 65, "unpushed");
        openAsBefore("code");
    }

    private static void process(Path processes, String id, String command, Path folder)
            throws IOException {
        final Path process = Files.createDirectories(processes.resolve(id));
        Files.writeString(process.resolve("cmdline"), command.replace(' ', '\0') + "\0");
        if (folder != null) Files.createSymbolicLink(process.resolve("cwd"), folder);
    }

    private static String look(Path processes, Path repository) throws IOException {
        final var looked =
                new HostPrograms(java.time.Duration.ofSeconds(30), 65536)
                        .run(
                                List.of(
                                        "/usr/bin/sh",
                                        "-c",
                                        ProjectRuntime.RUNNING_PUSH,
                                        "sh",
                                        processes.toString(),
                                        repository.toString()),
                                new byte[0],
                                ProjectRuntime.SAFE_ENV);
        return (looked.exitCode() + " " + looked.output()).strip();
    }

    // Harm: a running push is not seen, and the repository is deleted under it.
    @Test
    void theLookFindsAPushByTheFolderItWorksIn() throws Exception {
        final Path code = Files.createDirectory(root.resolve("code.git"));
        final Path other = Files.createDirectory(root.resolve("other.git"));
        final Path processes = Files.createDirectory(root.resolve("processes"));
        assertThat(look(processes, code)).as("it does not find itself").isEqualTo("1");
        process(processes, "9", "sh -c *receive-pack*", root);
        process(processes, "1", "/usr/local/bin/gitea web", code);
        process(processes, "20", "/usr/bin/git-receive-pack alpha/other.git", other);
        process(processes, "2", "", null);
        Files.writeString(processes.resolve("2/cmdline"), "");
        assertThat(look(processes, code)).as("none works in it").isEqualTo("0 none");
        Files.createDirectory(processes.resolve("25"));
        assertThat(look(processes, code))
                .as("one whose command cannot be read")
                .isEqualTo("0 running");
        host.files.removeTree(processes.resolve("25"));
        process(processes, "30", "/usr/bin/git-receive-pack alpha/code.git", code);
        assertThat(look(processes, code)).as("one over ssh").isEqualTo("0 running");
        Files.delete(processes.resolve("30/cwd"));
        assertThat(look(processes, code)).as("one it cannot look into").isEqualTo("0 running");
        host.files.removeTree(processes.resolve("30"));
        process(
                processes,
                "40",
                "/usr/bin/git -c credential.helper= receive-pack --stateless-rpc " + code,
                code);
        assertThat(look(processes, code)).as("one over http").isEqualTo("0 running");
    }

    // Harm: the processes of a real push look other than the ones written down above.
    @Test
    void theLookFindsARealPush() throws Exception {
        final Path code = Files.createDirectory(root.resolve("real.git"));
        ProjectTestGit.git(code, "init", "--bare", "-q");
        final Path repository = code.toRealPath();
        final Process push =
                new ProcessBuilder("/usr/bin/git", "receive-pack", repository.toString()).start();
        try {
            assertThat(push.getInputStream().read()).as("it answered its refs").isNotNegative();
            assertThat(look(Path.of("/proc"), repository)).isEqualTo("0 running");
        } finally {
            push.destroy();
        }
    }

    private void left(String name, String record) throws IOException {
        host.repositories.get("alpha/" + name).put("archived", true);
        Files.writeString(closing(name), record);
        ProjectFixture.mode(closing(name), 0600);
    }

    // Harm: a repository an administrator archived is opened for one of its name that is gone.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRecordOfADeletedRepositoryNeverOpensAnotherOfItsName(boolean takeOff) throws Exception {
        final List<String> deleted = new ArrayList<>();
        host.beforeCall =
                call -> {
                    if (!deleted.isEmpty()) throw new Killed();
                    if (call.method().equals("DELETE")) deleted.add(call.path());
                };
        assertThatThrownBy(() -> run("take-off")).isInstanceOf(Killed.class);
        host.beforeCall = call -> {};
        assertThat(host.repositories).as("deleted").doesNotContainKey("alpha/code");
        assertThat(closing("code")).as("before its record went").exists();
        host.repositories.put(
                "alpha/code", new LinkedHashMap<>(Map.of("name", "code", "archived", true)));
        if (takeOff) {
            afterLook =
                    (name, count) -> {
                        if (count == 3) arrived.put(name, WORK + "\n");
                    };
            refused(run("take-off"), 65, "unpushed");
        } else {
            new ProjectClosing(host.files, host.runtime).openLeft("alpha");
        }
        assertThat(closed("code")).as("the administrator's stays archived").isTrue();
        assertThat(closing("code")).as("the record meant none that is there").doesNotExist();
    }

    // Harm: a repository is opened although nothing says that this program closed it.
    @ParameterizedTest
    @ValueSource(strings = {"", "code\n", "0\n", "-1\n", "1 2\n"})
    void aRecordThatNamesNoIdOpensNothing(String record) throws Exception {
        left("code", record);
        assertThatThrownBy(() -> new ProjectClosing(host.files, host.runtime).openLeft("alpha"))
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining(closing("code").toString());
        assertThat(closed("code")).isTrue();
        assertThat(closing("code")).exists();
    }

    // Harm: a migration by hand fails on a repository a killed run left closed.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aMigrationByHandOpensWhatWasLeftClosed(boolean token) throws Exception {
        left("code", host.id("alpha/code") + "\n");
        final Answer answer = migrate(token ? ProjectFixture.CENTRAL_TOKEN : null);
        assertThat(answer.code()).as(answer.err()).isZero();
        openAsBefore("code");
    }

    // Harm: members push into an unfinished repository that is closed to be deleted.
    @Test
    void aMigrationLeavesAnUnfinishedRepositoryToItsLanding() throws Exception {
        left("code", host.id("alpha/code") + "\n");
        final Path landing = host.manifest().resolveSibling(".landing-code");
        Files.writeString(landing, "");
        ProjectFixture.mode(landing, 0600);
        assertThat(migrate(null).code()).as("its refs cannot be listed here").isEqualTo(69);
        assertThat(closed("code")).isTrue();
        assertThat(closing("code")).exists();
    }

    private Answer migrate(String token) {
        return host.runInput(
                "migrate",
                Json.write(
                        ProjectRecords.object("address", ProjectFixture.ADDRESS, "token", token)),
                "alpha");
    }
}
