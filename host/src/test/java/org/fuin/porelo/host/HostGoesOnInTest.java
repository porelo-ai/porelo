package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A task that goes on in an earlier task's branch. Harm: a person gets the right to push another
 * one's branch, or two tasks move one branch.
 */
class HostGoesOnInTest {
    private static final String BRANCH = "porelo/t1";

    @TempDir Path directory;
    private HostTaskFixture host;

    @BeforeEach
    void prepare() throws Exception {
        host = new HostTaskFixture(directory);
        host.make("third-task");
    }

    private String certificate(String key, String task) throws Exception {
        return certificate(key, "alpha", task);
    }

    private String certificate(String key, String project, String task) throws Exception {
        return host.certificate(
                "alice",
                key,
                List.of("task:" + project + ":" + task),
                "20261030000000Z:20261031000000Z",
                false,
                "porelo task " + task + " by alice");
    }

    private HostReadFixture.Answer start(String key, String task) throws Exception {
        return host.run(certificate(key, task), "task", "start", task);
    }

    private HostReadFixture.Answer goOn(String key, String task, String branch) throws Exception {
        return host.run(certificate(key, task), "task", "start", task, "--goes-on-in", branch);
    }

    private void end(String task) {
        final var answer = host.run("", "task", "end", "alpha", task);
        assertThat(answer.code()).as(answer.err()).isZero();
    }

    private void endedT1() throws Exception {
        assertThat(start("task", "t1").code()).isZero();
        end("t1");
    }

    private Map<String, Object> entry(Path record) throws Exception {
        return new LinkedHashMap<>(HostJson.object(HostJson.parse(Files.readString(record))));
    }

    /** The only record in the ended directory of project alpha. */
    private Path endedRecord() throws Exception {
        try (var files = Files.list(host.record("x").resolveSibling("ended"))) {
            return files.findFirst().orElseThrow();
        }
    }

    /** Records alice's entry as bob's, which the fixture's certificate check cannot make. */
    private void asBobs(Map<String, Object> entry, String file) throws Exception {
        entry.put("login", "bob");
        host.tree.put("/var/lib/porelo-host/tasks/bob/alpha/" + file, HostJson.write(entry) + "\n");
    }

    private void refused(
            HostReadFixture.Answer answer, int code, String words, Map<Path, String> before)
            throws Exception {
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        assertThat(answer.out()).as("a refused start answers nothing").isEmpty();
        assertThat(answer.err()).isEqualTo("porelo-host: " + words + "\n");
        assertThat(host.snapshot()).as("a refused start leaves no record").isEqualTo(before);
    }

    @Test
    void aTaskGoesOnInTheBranchOfItsPersonsEndedTask() throws Exception {
        endedT1();

        final var answer = goOn("other-task", "t2", BRANCH);

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(answer.out()).matches("[0-9a-f]{40}");
        assertThat(entry(host.record("t2")))
                .as("the branch as the forge names it, without refs/heads/")
                .containsEntry("goes_on_in", BRANCH);
        assertThat(new HostTasks(host.tree.files()).read("alice"))
                .as("it pushes the earlier task's branch and not one of its own")
                .extracting(HostTasks.Task::branch)
                .containsExactly(BRANCH);
        assertThat(host.run("", "task", "show", host.fingerprint("other-task")).out())
                .contains("\"goes_on_in\":\"porelo/t1\"");
    }

    @Test
    void aStartWithoutTheOptionRecordsNoBranchAndPushesItsOwn() throws Exception {
        assertThat(start("task", "t1").code()).isZero();
        assertThat(entry(host.record("t1"))).doesNotContainKey("goes_on_in");
        assertThat(new HostTasks(host.tree.files()).read("alice"))
                .extracting(HostTasks.Task::branch)
                .containsExactly(BRANCH);
    }

    @Test
    void aBranchWithNoEndedTaskOfThatNameIsRefused() throws Exception {
        assertThat(start("task", "t3").code()).isZero();
        final var before = host.snapshot();
        refused(
                goOn("other-task", "t2", BRANCH),
                65,
                "branch porelo/t1: no ended task t1 of alice is recorded in project alpha",
                before);
    }

    @Test
    void aTaskThatHasNotEndedKeepsItsBranch() throws Exception {
        assertThat(start("task", "t1").code()).isZero();
        final var before = host.snapshot();
        refused(
                goOn("other-task", "t2", BRANCH),
                65,
                "branch porelo/t1: task t1 of project alpha has not ended",
                before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aNameAnotherPersonHadTooProvesNoOwner(boolean ended) throws Exception {
        endedT1();
        final Path mine = endedRecord();
        final var theirs = entry(mine);
        if (!ended) theirs.remove("ended");
        asBobs(theirs, ended ? "ended/" + mine.getFileName() : "t1.json");
        final var before = host.snapshot();
        refused(
                goOn("other-task", "t2", BRANCH),
                65,
                "branch porelo/t1: task t1 of project alpha is also recorded for another person",
                before);
    }

    @Test
    void anEndedTaskOfAnotherProjectGivesNoBranchHere() throws Exception {
        host.tree.person("alice", "member=alpha developer\nmember=beta developer\n", "");
        assertThat(host.run(certificate("task", "beta", "t1"), "task", "start", "t1").code())
                .isZero();
        assertThat(host.run("", "task", "end", "beta", "t1").code()).isZero();
        final var before = host.snapshot();
        refused(
                goOn("other-task", "t2", BRANCH),
                65,
                "branch porelo/t1: no ended task t1 of alice is recorded in project alpha",
                before);
    }

    @Test
    void twoTasksNeverGoOnInOneBranch() throws Exception {
        endedT1();
        assertThat(goOn("other-task", "t2", BRANCH).code()).isZero();
        final var before = host.snapshot();
        refused(
                goOn("third-task", "t3", BRANCH),
                65,
                "branch porelo/t1 of project alpha is worked on by task t2",
                before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"alice", "bob"})
    void theEarlierNameStartsOnlyOnceTheTaskInItsBranchHasEnded(String holder) throws Exception {
        endedT1();
        assertThat(goOn("other-task", "t2", BRANCH).code()).isZero();
        if (holder.equals("bob")) {
            final var theirs = entry(host.record("t2"));
            Files.delete(host.record("t2"));
            asBobs(theirs, "t2.json");
        }
        final var before = host.snapshot();
        refused(
                start("third-task", "t1"),
                65,
                "branch porelo/t1 of project alpha is worked on by task t2",
                before);

        if (holder.equals("bob")) {
            Files.delete(host.tree.path("/var/lib/porelo-host/tasks/bob/alpha/t2.json"));
        } else {
            end("t2");
        }
        final var again = start("third-task", "t1");
        assertThat(again.code()).as(again.err()).isZero();
        assertThat(host.record("t1")).exists();
    }

    @Test
    void anEndedTaskPushesTheBranchNoMoreAndItsRecordStillNamesIt() throws Exception {
        endedT1();
        assertThat(goOn("other-task", "t2", BRANCH).code()).isZero();
        end("t2");
        assertThat(new HostTasks(host.tree.files()).read("alice")).isEmpty();
        assertThat(new HostTasks(host.tree.files()).readAll())
                .extracting(HostTasks.Task::goesOnIn)
                .containsExactlyInAnyOrder(null, BRANCH);
        assertThat(goOn("third-task", "t3", BRANCH).code())
                .as("the branch is free for the next one")
                .isZero();
    }

    @Test
    void theSameCertificateAgainKeepsTheRecordOnlyWithTheSameBranch() throws Exception {
        endedT1();
        assertThat(start("third-task", "t3").code()).isZero();
        end("t3");
        final String certificate = certificate("other-task", "t2");
        final String[] first = {"task", "start", "t2", "--goes-on-in", BRANCH};
        assertThat(host.run(certificate, first).code()).isZero();
        final var before = host.snapshot();
        final var again = host.run(certificate, first);
        assertThat(again.code()).as(again.err()).isZero();
        assertThat(host.snapshot()).isEqualTo(before);

        refused(
                host.run(certificate, "task", "start", "t2", "--goes-on-in", "porelo/t3"),
                65,
                "task t2 is recorded already, with another branch than porelo/t3",
                before);
        refused(
                host.run(certificate, "task", "start", "t2"),
                65,
                "task t2 is recorded already, with branch porelo/t1",
                before);
    }

    @Test
    void aStartedTaskCannotTakeABranchByStartingAgain() throws Exception {
        endedT1();
        final String certificate = certificate("other-task", "t2");
        assertThat(host.run(certificate, "task", "start", "t2").code()).isZero();
        final var before = host.snapshot();
        refused(
                host.run(certificate, "task", "start", "t2", "--goes-on-in", BRANCH),
                65,
                "task t2 is recorded already, with another branch than porelo/t1",
                before);
    }

    @Test
    void aRefusalForAnotherReasonNamesTheBranchToo() throws Exception {
        endedT1();
        assertThat(start("other-task", "t2").code()).isZero();
        final var before = host.snapshot();
        refused(
                goOn("third-task", "t2", BRANCH),
                65,
                "branch porelo/t1: task t2 is recorded already, with another certificate",
                before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aForgeThatMakesNoTokenLeavesNoRecordToHoldTheBranch(boolean goesOn) throws Exception {
        endedT1();
        final var before = host.snapshot();
        host.failIdentity = "porelo-alice";
        final var answer = goesOn ? goOn("other-task", "t2", BRANCH) : start("other-task", "t2");
        assertThat(answer.code()).as(answer.err()).isNotZero();
        assertThat(answer.out()).isEmpty();
        if (goesOn) assertThat(answer.err()).startsWith("porelo-host: branch porelo/t1: ");
        assertThat(host.snapshot()).isEqualTo(before);

        host.failIdentity = "";
        final var later = goesOn ? goOn("other-task", "t2", BRANCH) : start("other-task", "t2");
        assertThat(later.code()).as(later.err()).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailedRetryKeepsTheRecordThatWasThereBefore(boolean goesOn) throws Exception {
        endedT1();
        final String certificate = certificate("other-task", "t2");
        final String[] words =
                goesOn
                        ? new String[] {"task", "start", "t2", "--goes-on-in", BRANCH}
                        : new String[] {"task", "start", "t2"};
        assertThat(host.run(certificate, words).code()).isZero();
        final var before = host.snapshot();
        host.failIdentity = "porelo-alice";
        assertThat(host.run(certificate, words).code()).isNotZero();
        assertThat(host.snapshot()).as("the running task's record stays").isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "t1",
                "refs/heads/porelo/t1",
                "porelo/",
                "porelo/T1",
                "porelo/../t1",
                "porelo/t1/more",
                "main"
            })
    void aBranchThatIsNoTasksIsWrongUse(String branch) throws Exception {
        final String certificate = certificate("other-task", "t2");
        final var before = host.snapshot();
        refused(
                host.run(certificate, "task", "start", "t2", "--goes-on-in", branch),
                64,
                "--goes-on-in takes the branch of an earlier task, porelo/<task>",
                before);
        assertThat(host.calls).isEmpty();
    }

    @Test
    void aTasksOwnBranchIsWrongUse() throws Exception {
        final var before = host.snapshot();
        refused(
                goOn("task", "t1", BRANCH),
                64,
                "--goes-on-in porelo/t1 is the own branch of task t1",
                before);
    }

    @Test
    void theOptionIsTakenOnceAndWithItsBranch() throws Exception {
        final String certificate = certificate("other-task", "t2");
        final var before = host.snapshot();
        for (final String words :
                List.of(
                        "task start t2 --goes-on-in",
                        "task start t2 --goes-on-in porelo/t1 --goes-on-in porelo/t3")) {
            final var answer = host.run(certificate, words.split(" "));
            assertThat(answer.code()).as(answer.err()).isEqualTo(64);
            assertThat(answer.out()).isEmpty();
        }
        assertThat(host.snapshot()).isEqualTo(before);
    }

    @Test
    void aRecordWithABranchThatIsNoTasksIsNotRead() throws Exception {
        assertThat(start("task", "t1").code()).isZero();
        final var broken = entry(host.record("t1"));
        broken.put("goes_on_in", "main");
        Files.writeString(host.record("t1"), HostJson.write(broken));
        assertThat(start("other-task", "t2").err()).contains("holds no valid task record");
    }
}
