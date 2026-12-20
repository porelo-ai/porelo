package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for {@link StartLines}, {@link StartRefusal}, {@link Notice}, {@link PrintedNotices} and
 * {@link NoticeWriter}: a start's words and exit codes are written once, and a command line prints
 * them as it did when the start printed them itself.
 */
class StartLinesTest {

    private static final String NL = System.lineSeparator();

    @ParameterizedTest
    @EnumSource(StartRefusal.class)
    void everyRefusalHasAnExitCodeAndLines(final StartRefusal reason) {
        final StartResult.Refused refused =
                new StartResult.Refused(reason, List.of("marker"), false);

        assertThat(reason.exitCode()).isNotZero();
        assertThat(refused.exitCode()).isEqualTo(reason.exitCode());
        assertThat(StartLines.lines(refused)).containsExactly("porelo: marker");
    }

    @Test
    void theExitCodesAreThoseTheStartAnsweredAsNumbers() {
        assertThat(StartRefusal.WRONG_USE.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.NOT_SET_UP.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.PROJECT_REFUSED.exitCode()).isEqualTo(2);
        assertThat(StartRefusal.CENTRAL_BEHIND.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.SETTINGS_REFUSED.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.AGENT_REFUSED.exitCode()).isEqualTo(2);
        assertThat(StartRefusal.MACHINE_UNSUPPORTED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.TOOL_SETTINGS_REFUSED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.NAME_TAKEN.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.LEFTOVER_NOT_DELETED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.VAULT_LOCKED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.VAULT_NEEDED.exitCode()).isEqualTo(77);
        assertThat(StartRefusal.GIVEN_UNSCREENED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.GIVEN_WITHHELD.exitCode()).isEqualTo(65);
    }

    @Test
    void theExitCodesOfTheRefusalsOfAnExistingTaskAreThoseItAnsweredAsNumbers() {
        assertThat(StartRefusal.CREDENTIAL_REFUSED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.SIGN_IN_NEEDED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.TASK_RUNNING.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.TASK_KEPT_AS_MADE.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.TASK_OF_ANOTHER_PROJECT.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.PARTS_BROKEN.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.RIGHTS_CHANGED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.LAST_RUN_NOT_KEPT.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.LAST_RUN_JUST_ENDED.exitCode()).isEqualTo(75);
        assertThat(StartRefusal.RUN_PLACE_NOT_REACHED.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.TASK_PREDATES_RESTART.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.HELPERS_NOT_UP.exitCode()).isEqualTo(70);
    }

    @Test
    void theExitCodesOfTheRefusalsOfAStartsAgentAndHelpersAreThoseItAnsweredAsNumbers() {
        assertThat(StartRefusal.HOST_NEVER_MET.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.UPSTREAM_UNREADABLE.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.AGENT_MISSING.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.AGENT_UNAVAILABLE.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.BRANCH_TAKEN.exitCode()).isEqualTo(64);
        assertThat(StartRefusal.PULL_REQUEST_ENDED.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.PULL_REQUEST_MOVED.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.EARLIER_WORK.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.SECRETS_FOUND.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.GATE_NOT_OPEN.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.CONVERSATIONS_UNREACHABLE.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.NOTHING_TO_READ.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.HOST_REFUSED.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.HOST_UNREACHABLE.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.CERTIFICATION_REFUSED.exitCode()).isEqualTo(65);
        assertThat(StartRefusal.CERTIFICATES_REFUSED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.BROKER_DOWN.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.MCP_MISSING.exitCode()).isEqualTo(69);
        assertThat(StartRefusal.MCP_FAILED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.PROFILE_NOT_KEPT.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.COMMAND_FAILED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.SETUP_FAILED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.START_FAILED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.NO_PROMPT.exitCode()).isEqualTo(2);
        assertThat(StartRefusal.BINARY_REFUSED.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.RUN_NOT_BEGUN.exitCode()).isEqualTo(70);
        assertThat(StartRefusal.EFFORT_GONE.exitCode()).isEqualTo(64);
    }

    @Test
    void aDetailThatBeginsWithASpaceKeepsThePrefix() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.TASK_RUNNING,
                                        List.of("marker is running", "  indented"),
                                        false)))
                .containsExactly("porelo: marker is running", "porelo:   indented");
    }

    @Test
    void aDetailOfSeveralLinesHasThePrefixOnItsFirstLineOnly() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.TASK_RUNNING,
                                        List.of("marker is running\n       go into it"),
                                        false)))
                .containsExactly("porelo: marker is running", "       go into it");
    }

    @Test
    void aDetailKeepsItsTrailingEmptyLine() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.TASK_RUNNING, List.of("first\n"), false)))
                .containsExactly("porelo: first", "");
    }

    @Test
    void aRefusalBeforeAnythingIsMadeEndsWithTheLineThatSaysSo() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.SETTINGS_REFUSED,
                                        List.of("first", "second"),
                                        true)))
                .containsExactly("porelo: first", "porelo: second", "porelo: nothing was created");
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.SETTINGS_REFUSED, List.of(), true)))
                .containsExactly("porelo: nothing was created");
    }

    @Test
    void aFailureSaysItsDetail() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Failed(
                                        StartRefusal.LEFTOVER_NOT_DELETED, List.of("marker"))))
                .containsExactly("porelo: marker");
        assertThat(new StartResult.Failed(StartRefusal.LEFTOVER_NOT_DELETED, List.of()).exitCode())
                .isEqualTo(70);
    }

    @Test
    void anEndWithoutAWordOfItsOwnHasNoLinesAndKeepsItsCode() {
        assertThat(StartLines.lines(new StartResult.Started(3))).isEmpty();
        assertThat(new StartResult.Started(3).exitCode()).isEqualTo(3);
        assertThat(StartLines.lines(new StartResult.BroughtBack(5))).isEmpty();
        assertThat(new StartResult.BroughtBack(5).exitCode()).isEqualTo(5);
        assertThat(StartLines.lines(new StartResult.Previewed())).isEmpty();
        assertThat(new StartResult.Previewed().exitCode()).isZero();
        assertThat(StartLines.lines(new StartResult.Ended(69))).isEmpty();
        assertThat(new StartResult.Ended(69).exitCode()).isEqualTo(69);
    }

    @Test
    void eachKindOfNoticeHasItsLines() {
        assertThat(StartLines.lines(Notice.said("task           marker")))
                .containsExactly("task           marker");
        assertThat(StartLines.lines(Notice.blank())).containsExactly("");
        assertThat(StartLines.lines(Notice.warning("porelo: marker")))
                .containsExactly("porelo: marker");
        assertThat(StartLines.lines(Notice.printed(Notice.Stream.ERR, "one\ntwo\nbegun")))
                .containsExactly("one", "two", "begun");
    }

    @Test
    void aNoticeKeepsToTheStreamOfItsKind() {
        assertThatThrownBy(() -> new Notice(Notice.Stream.ERR, Notice.Kind.SAID, "marker"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Notice(Notice.Stream.OUT, Notice.Kind.WARNING, "marker"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Notice(Notice.Stream.OUT, Notice.Kind.BLANK, "marker"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCommandLinePrintsProgressToItsOutputAndTheRestToItsErrorWriter() {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final PrintedNotices printed =
                new PrintedNotices(new PrintWriter(out), new PrintWriter(err));

        printed.notice(Notice.said("task           marker"));
        printed.notice(Notice.blank());
        printed.notice(Notice.warning("porelo: careful"));
        printed.notice(Notice.printed(Notice.Stream.OUT, "Go on? [y/N] "));
        printed.ended(new StartResult.Refused(StartRefusal.WRONG_USE, List.of("marker"), true));
        printed.flush();

        assertThat(out.toString()).isEqualTo("task           marker" + NL + NL + "Go on? [y/N] ");
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: careful"
                                + NL
                                + "porelo: marker"
                                + NL
                                + "porelo: nothing was created"
                                + NL);
    }

    @Test
    void printedTextBecomesANoticeAsItIsWrittenAndAFlushIsPassedOn() {
        final List<Notice> said = new ArrayList<>();
        final int[] flushes = {0};
        final NoticeWriter writer =
                NoticeWriter.of(
                        new StartNotices() {
                            @Override
                            public void notice(final Notice notice) {
                                said.add(notice);
                            }

                            @Override
                            public void ended(final StartResult result) {}

                            @Override
                            public void flush() {
                                flushes[0]++;
                            }
                        },
                        Notice.Stream.ERR);

        writer.print("Go on? ");
        assertThat(said).containsExactly(Notice.printed(Notice.Stream.ERR, "Go on? "));

        writer.println("porelo: first");
        assertThat(said.stream().map(Notice::text).reduce("", String::concat))
                .isEqualTo("Go on? porelo: first" + NL);
        assertThat(said).allMatch(each -> each.kind() == Notice.Kind.PRINTED);

        writer.flush();
        assertThat(flushes[0]).isEqualTo(1);
    }

    @Test
    void aLineAPartOfTheStartPrintsReachesAnAutoFlushingWriterAtOnce() {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final PrintedNotices printed =
                new PrintedNotices(
                        new PrintWriter(new java.io.BufferedWriter(out), true),
                        new PrintWriter(new java.io.BufferedWriter(err), true));
        final NoticeWriter writer = NoticeWriter.of(printed, Notice.Stream.OUT);

        writer.println("policy    marker");

        assertThat(out.toString())
                .as("as the writer's own println flushed it")
                .isEqualTo("policy    marker" + NL);
    }

    @Test
    void textBegunOnTheOutputComesBeforeALineOnTheErrorStreamOfOneWriter() {
        final StringWriter both = new StringWriter();
        final PrintWriter sink = new PrintWriter(both, true);
        final PrintedNotices printed = new PrintedNotices(sink, sink);
        final NoticeWriter out = NoticeWriter.of(printed, Notice.Stream.OUT);
        final NoticeWriter err = NoticeWriter.of(printed, Notice.Stream.ERR);

        out.print("question? ");
        err.println("porelo: warning");

        assertThat(both.toString()).isEqualTo("question? porelo: warning" + NL);
    }

    @Test
    void aDetailOfSeveralLinesGivesEachItsOwnLine() {
        assertThat(
                        StartLines.lines(
                                new StartResult.Refused(
                                        StartRefusal.WRONG_USE,
                                        List.of("first\nsecond\nthird"),
                                        true)))
                .containsExactly("porelo: first", "second", "third", "porelo: nothing was created");
    }

    @Test
    void aReadOnlyStartWithNothingToReadSaysItsRepositoryCouldNotBeRead() {
        assertThat(TaskLaunch.nothingToRead(true, "r", "p"))
                .isEqualTo(
                        "repository 'r' could not be read here, so this task would have nothing to"
                                + " read; fix what is said above and start again");
    }

    @Test
    void aStartOfTheWholeProjectWithNothingToReadSaysNoRepositoryCouldBeRead() {
        assertThat(TaskLaunch.nothingToRead(false, "r", "p"))
                .isEqualTo(
                        "no repository of 'p' could be read here, so this task would have nothing"
                                + " to read; fix what is said above and start again");
    }
}
