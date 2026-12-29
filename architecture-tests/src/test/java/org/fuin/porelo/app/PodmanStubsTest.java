package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps a new test file outside the runtime module from stubbing a Podman command fragment through
 * {@code FakeCommandRunner}: a test of area logic starts, lists and stops a task through the
 * in-memory runtime, and only the runtime's own tests know Podman's command lines.
 *
 * <p>A source scan of every Java file outside {@code runtime/} and {@code architecture-tests/},
 * comments stripped by {@link JavaSource}, so a comment opener inside a literal opens none. A file
 * stubs a fragment when it calls {@code answering}, {@code failing}, {@code timingOut}, {@code
 * only} or {@code missing} with a string literal first, on the call's line or the next, that is a
 * Podman fragment: trimmed, it is {@code podman} or starts with {@code podman }, it holds a Go
 * template's field, two opening braces and a dot, which only Podman's {@code --format} reads among
 * the programs Porelo runs, or its first word is a subcommand Porelo's runtime gives Podman. A
 * fragment held in a constant is not read; the words are Podman's own, so a word such as {@code ps}
 * counts even where a file meant another program by it.
 *
 * <p>Every file that stubs one today is a frozen exception, named by its path; a file named here
 * that no longer stubs one fails, and the list's size is pinned to its bound, so each file taken
 * off it lowers the bound and the list only shrinks.
 */
class PodmanStubsTest {

    /**
     * The modules whose files are not read: the runtime, and the scans with their planted files.
     */
    private static final List<String> LEFT_OUT = List.of("runtime/", "architecture-tests/");

    /** A call of a fake runner's stub or lookup with a literal first; group 2 is the literal. */
    private static final Pattern CALL =
            Pattern.compile(
                    "\\.(answering|failing|timingOut|only|missing)\\(\\s*\"((?:[^\"\\\\\\n]|\\\\.)*)\"");

    /** The subcommands Porelo's runtime gives Podman. */
    static final Set<String> SUBCOMMANDS =
            Set.of(
                    "build",
                    "container",
                    "cp",
                    "create",
                    "diff",
                    "exec",
                    "image",
                    "images",
                    "info",
                    "inspect",
                    "ps",
                    "rm",
                    "rmi",
                    "run",
                    "start",
                    "stop",
                    "top",
                    "version");

    /** The size of the frozen list, lowered with each file taken off it. */
    // A split class counts once for each file.
    private static final int FROZEN_BOUND = 106;

    /** The files that stub a Podman fragment today: they only go. */
    private static final Set<String> FROZEN =
            Set.of(
                    "apps/app-task/src/test/java/org/fuin/porelo/app/task/AgentRunTest.java",
                    "apps/app-task/src/test/java/org/fuin/porelo/app/task/LaunchCleanupTest.java",
                    "apps/app-task/src/test/java/org/fuin/porelo/app/task/StepWorld.java",
                    "apps/app-task/src/test/java/org/fuin/porelo/app/task/TaskBringBackTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/ClearanceJournalLifetimeTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/DoctorMessagesTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/HoldJournalLifetimeTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/HostServiceWiringTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/KeepCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/MailboxLifetimeTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/MessageWatchLoopsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/OptionsThatWereNullTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/PanicCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/ProjectDefaultRemoveTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/ProjectTasksArePeersTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/ReachTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/ResumeVaultOfferTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/RunningEgressTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/SenderMarkWiringTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/StalePauseProbeTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/StartCredentialEffectsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/StartProgressReviewTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TalkPassProjectTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskCertifyCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskDoneTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskInventoryEndedTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskLabelTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskLifecycleCommandsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskLimitsLineTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskNamesBothWaysCommandsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskRepositoriesTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskResultTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskRunLimitTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskStatusIdentityTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/TaskStopTakesResultTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/VaultLockCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/taskstate/GoneContainerTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/account/HostVaultConnectionTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/base/ProjectDeletionTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/base/PullRequestPinsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/taskstate/RecognizedTasksTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/base/RecordedIdReachesEveryActTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/base/RunningClearanceTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/base/RuntimeSettingsReachTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/taskstate/TaskReservationsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/messaging/StartStepsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/messaging/TaskMailIdentityTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/messaging/TaskRoomSweepTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/messaging/TransportConversationsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/messaging/TransportRoomMembersTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/BuildsWiringTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/ProjectInventoryTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/ProjectReadinessTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskActivityTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskCallerKeyTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskCertificatesTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskInventoryWaitingTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskRunPlaceTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/model/TaskStopAsksAgentTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/project/ClearingTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/project/PruneTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/project/TaskStopSurvivorsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/project/VaultClearingTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/AgentRunPinTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/CallerKeyClaimsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/CertifiedAheadStartTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/NoAgentTaskTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/RecoverOfferTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/RestartReturnsTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/RunLimitWatchTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/RunSettlingTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/StartExistingPinTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/StartExistingReasonTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/StartRefusalPinTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/StartRunPinTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskAttachCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskBuildsHelperTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskListWatchTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskMarkTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskResumerTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandPlacesTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandResumeTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandSessionTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandSupport.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskRunCommandTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/task/TaskStopperTest.java",
                    "apps/app/src/test/java/org/fuin/porelo/app/vault/AgentLoginTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/AfterRestartRowsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/DefaultNamedMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/EndedAnswerMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/FirstPodmanCallTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/GateApprovalBranchTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/ImageSettingsMethodTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/McpTaskSocketsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/PoreloDaemonTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/RestartPassesTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/RunPlacesTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/ScreenPagingTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/StartAnswerPinTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/StartReasonPinTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/StartsHeldMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/TaskDoneMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/TaskReportMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/TaskResultMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/TaskShowMethodsTest.java",
                    "daemon/src/test/java/org/fuin/porelo/daemon/WatchChangeTest.java");

    /** A known stub, which the scan must find. */
    private static final String KNOWN_HIT =
            "daemon/src/test/java/org/fuin/porelo/daemon/FirstPodmanCallTest.java";

    private static final String PLANTED = "PlantedPodmanStub.java";

    @Test
    void noFileOutsideTheRuntimeStubsAPodmanFragmentBeyondTheFrozenOnes() {
        final Map<String, List<String>> found = scan(RepositoryFiles.root());

        assertThat(misfits(found.keySet(), FROZEN))
                .as(
                        "the files that stub a Podman fragment and are not listed, and the listed"
                                + " ones that no longer do")
                .isEmpty();
    }

    @Test
    void theFrozenListOnlyShrinks() {
        holdsItsBound(FROZEN, FROZEN_BOUND);
    }

    @Test
    void aFrozenListAboveItsBoundFails() {
        final Set<String> more = new TreeSet<>(FROZEN);
        more.add("apps/app/src/test/java/org/fuin/porelo/app/Added.java");

        assertThatThrownBy(() -> holdsItsBound(more, FROZEN_BOUND))
                .as("the frozen list with one entry more")
                .hasMessageContaining("the frozen list only shrinks");
    }

    @Test
    void aFrozenListBelowItsBoundFailsUntilTheBoundIsLowered() {
        final Set<String> fewer = new TreeSet<>(FROZEN);
        fewer.remove(KNOWN_HIT);

        assertThatThrownBy(() -> holdsItsBound(fewer, FROZEN_BOUND))
                .as("the frozen list with one entry fewer")
                .hasMessageContaining("lower FROZEN_BOUND");
    }

    @Test
    void theScanFindsAKnownStub() {
        assertThat(scan(RepositoryFiles.root()))
                .as("the scan of this repository")
                .containsKey(KNOWN_HIT);
        assertThat(scan(RepositoryFiles.root()).get(KNOWN_HIT))
                .as("the fragments of the known stub")
                .contains("podman ps");
    }

    @Test
    void aListedFileThatNoLongerStubsFails() {
        final String listed = "apps/app/src/test/java/org/fuin/porelo/app/Gone.java";

        assertThat(misfits(Set.of(), Set.of(listed)))
                .containsExactly("listed, but stubs none: " + listed);
    }

    @Test
    void aPlantedFileThatStubsAPodmanFragmentFails(@TempDir final Path directory)
            throws IOException {
        final Path source =
                RepositoryFiles.root()
                        .resolve("architecture-tests/src/test/java/org/fuin/porelo/app/" + PLANTED);
        final String planted = "apps/app/src/test/java/org/fuin/porelo/app/" + PLANTED;
        Files.createDirectories(directory.resolve(planted).getParent());
        Files.copy(source, directory.resolve(planted));

        assertThat(misfits(scan(directory).keySet(), FROZEN))
                .as("the misfits of a folder with the planted file")
                .contains("not listed: " + planted);
    }

    @Test
    void theScanFindsEveryFormOfAFragment(@TempDir final Path directory) throws IOException {
        final String forms =
                plant(
                        directory,
                        "Forms.java",
                        "class Forms {\n  void stub(FakeCommandRunner runner) {\n"
                                + "    runner.answering(\"ps\", \"\");\n"
                                + "    runner.failing(\"  podman stop\", 125, \"\");\n"
                                + "    runner.timingOut(\"{{.State.Pid}}\");\n"
                                + "    runner.answering(\n        \" create \", \"0123\");\n"
                                + "    runner.only(\"container inspect --format {{.Id}}\");\n"
                                + "    runner.missing(\"podman\");\n"
                                + "  }\n}\n");

        assertThat(scan(directory))
                .as("the scan of a folder with every form of a fragment")
                .containsOnly(
                        Map.entry(
                                forms,
                                List.of(
                                        "ps",
                                        "  podman stop",
                                        "{{.State.Pid}}",
                                        " create ",
                                        "container inspect --format {{.Id}}",
                                        "podman")));
    }

    @Test
    void anotherProgramsFragmentOrAComment(@TempDir final Path directory) throws IOException {
        plant(
                directory,
                "Others.java",
                "class Others {\n  void stub(FakeCommandRunner runner) {\n"
                        + "    runner.answering(\"for-each-ref\", \"\");\n"
                        + "    runner.answering(\"capture-pane\", \"\");\n"
                        + "    runner.failing(\"echo marker\", 1, \"\");\n"
                        + "    runner.only(\"task start fix\");\n"
                        + "    runner.answering(\"podmanish\", \"\");\n"
                        + "    // runner.answering(\"podman ps\", \"\");\n"
                        + "    /* runner.only(\"ps\"); */\n"
                        + "    String url = \"http://example.org/\"; // runner.only(\"ps\")\n"
                        + "    runner.answering(NAME, \"\");\n"
                        + "  }\n}\n");

        assertThat(scan(directory)).as("the scan of a folder with no Podman fragment").isEmpty();
    }

    @Test
    void aTextBlockHoldingABlockCommentOpenerHidesNoStub(@TempDir final Path directory)
            throws IOException {
        final String opener =
                plant(
                        directory,
                        "Opener.java",
                        "class Opener {\n  String text = \"\"\"\n      /* no comment\n      \"\"\";\n"
                                + "  void stub(FakeCommandRunner runner) {\n"
                                + "    runner.answering(\"podman ps\", \"\");\n"
                                + "  }\n}\n");

        assertThat(scan(directory))
                .as("the scan of a file whose text block holds a /* and no */")
                .containsOnly(Map.entry(opener, List.of("podman ps")));
    }

    @Test
    void aTextBlockHoldingALineCommentOpenerHidesNoStub(@TempDir final Path directory)
            throws IOException {
        final String line =
                plant(
                        directory,
                        "Line.java",
                        "class Line {\n  void stub(FakeCommandRunner runner) {\n"
                                + "    String url = \"\"\"\n        http://example.org/\"\"\";"
                                + " runner.answering(\"podman ps\", \"\");\n"
                                + "  }\n}\n");

        assertThat(scan(directory))
                .as("the scan of a file whose text block holds a // before the stub on its line")
                .containsOnly(Map.entry(line, List.of("podman ps")));
    }

    @Test
    void aTextBlockHoldingAnEscapedDelimiterHidesNoStub(@TempDir final Path directory)
            throws IOException {
        final String escaped =
                plant(
                        directory,
                        "Escaped.java",
                        "class Escaped {\n  String text = \"\"\"\n      \\\"\"\" /* no comment\n"
                                + "      \"\"\";\n"
                                + "  void stub(FakeCommandRunner runner) {\n"
                                + "    runner.answering(\"podman ps\", \"\");\n"
                                + "  }\n}\n");

        assertThat(scan(directory))
                .as("the scan of a file whose text block holds an escaped \\\"\"\" and a /*")
                .containsOnly(Map.entry(escaped, List.of("podman ps")));
    }

    @Test
    void theRuntimeAndTheScansAreLeftOut(@TempDir final Path directory) throws IOException {
        for (final String module : List.of("runtime", "architecture-tests", "daemon")) {
            final Path file = directory.resolve(module + "/src/test/java/Kit.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "class Kit { Object o = runner.answering(\"ps\", \"\"); }\n");
        }

        assertThat(scan(directory).keySet())
                .as("the files found in a folder with a stub in three modules")
                .containsExactly("daemon/src/test/java/Kit.java");
    }

    /** Each file outside the left-out modules that stubs a fragment, with its fragments. */
    private static Map<String, List<String>> scan(final Path root) {
        final Map<String, List<String>> found = new TreeMap<>();
        final List<Path> files;
        try {
            files = RepositoryFiles.of(root);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        for (final Path file : files) {
            final String path = root.relativize(file).toString().replace('\\', '/');
            if (!path.endsWith(".java") || LEFT_OUT.stream().anyMatch(path::startsWith)) {
                continue;
            }
            final List<String> fragments = fragments(read(file));
            if (!fragments.isEmpty()) {
                found.put(path, fragments);
            }
        }
        return found;
    }

    /** The Podman fragments a source's stubs and lookups name, in order. */
    private static List<String> fragments(final String source) {
        final List<String> fragments = new ArrayList<>();
        final Matcher call = CALL.matcher(JavaSource.withoutComments(source));
        while (call.find()) {
            if (podman(call.group(2))) {
                fragments.add(call.group(2));
            }
        }
        return fragments;
    }

    /** Whether a literal is a Podman fragment. */
    static boolean podman(final String literal) {
        final String fragment = literal.strip();
        if (fragment.equals("podman") || fragment.startsWith("podman ")) {
            return true;
        }
        if (fragment.contains("{{.")) {
            return true;
        }
        final String first = fragment.split("\\s+", 2)[0];
        return SUBCOMMANDS.contains(first.toLowerCase(Locale.ROOT));
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The files found and not listed, and the listed ones not found. */
    private static List<String> misfits(final Set<String> found, final Set<String> frozen) {
        final List<String> misfits = new ArrayList<>();
        found.stream()
                .filter(path -> !frozen.contains(path))
                .sorted()
                .forEach(path -> misfits.add("not listed: " + path));
        frozen.stream()
                .filter(path -> !found.contains(path))
                .sorted()
                .forEach(path -> misfits.add("listed, but stubs none: " + path));
        return misfits;
    }

    /**
     * Fails unless the list holds exactly its bound: above it, the list grew; below it, the bound
     * was not lowered with the file taken off.
     */
    private static void holdsItsBound(final Set<String> list, final int bound) {
        assertThat(list.size())
                .as(
                        "the frozen list only shrinks: it holds %d entries; a file taken off it"
                                + " must lower FROZEN_BOUND with it",
                        bound)
                .isEqualTo(bound);
    }

    private static String plant(final Path directory, final String name, final String text)
            throws IOException {
        final String path = "module/src/test/java/" + name;
        final Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return path;
    }
}
