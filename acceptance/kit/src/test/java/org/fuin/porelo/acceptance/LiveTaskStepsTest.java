package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tests for what {@link LiveTaskSteps} builds and reads, nowhere near a machine. */
class LiveTaskStepsTest {

    private static final String SECRET = "sk-or-v1-0123456789abcdef";

    private static final java.util.function.UnaryOperator<String> SHOWN = text -> text;

    @Test
    void startsATaskThatIsLeftRunningAndAsksNobody() {
        assertThat(LiveTaskSteps.startCommand("live", "agent-a", "openrouter"))
                .isEqualTo(
                        "timeout 900 porelo task start --project 'live' --repository 'live' --agent 'agent-a'"
                                + " --provider 'openrouter' --detach --json --clearance deny");
    }

    @Test
    void leavesTheProviderToTheAgentWhenNoneIsNamed() {
        assertThat(LiveTaskSteps.startCommand("live", "pi", null))
                .doesNotContain("--provider")
                .endsWith("--agent 'pi' --detach --json --clearance deny");
    }

    @Test
    void namesTheTaskBeforeItsOptionsWhenTheScenarioChoseOne() {
        assertThat(LiveTaskSteps.startCommand("image", "live", "pi", null))
                .startsWith(
                        "timeout 900 porelo task start 'image' --project 'live' --repository 'live'");
    }

    @Test
    void refusesATaskNameThatIsNotOne() {
        assertThatThrownBy(() -> LiveTaskSteps.startCommand("t; echo marker", "live", "pi", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesSomethingNoProjectCouldBeCalled() {
        assertThatThrownBy(() -> LiveTaskSteps.startCommand("p; echo marker", "pi", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsTheContainerAndTheStateDirectoryFromWhatAStartAnswered() {
        assertThat(LiveTaskSteps.task(Recorded.answer("task-start.json")))
                .hasValueSatisfying(
                        task -> {
                            assertThat(task.container()).isEqualTo("porelo-live_live");
                            assertThat(task.state())
                                    .isEqualTo("/run/user/1000/porelo/tasks/porelo-live_live");
                        });
    }

    @Test
    void theStartReaderFailsNamingAFieldTheAnswerLost() {
        final String withoutSidecar = Recorded.without("task-start.json", "sidecar");

        assertThatThrownBy(() -> LiveTaskSteps.task(withoutSidecar))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no sidecar");
        assertThatThrownBy(() -> LiveTaskSteps.notStarted(0, withoutSidecar, SHOWN))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no sidecar");
    }

    @Test
    void aRefusedStartStartedNothingAndSaysItsRefusal() {
        final String refused = Recorded.answer("task-start-refused.json");

        assertThat(LiveTaskSteps.task(refused)).isEmpty();
        assertThat(LiveTaskSteps.notStarted(78, refused, SHOWN))
                .contains("AGENT_REFUSED")
                .contains("exit 78")
                .contains("refuses the provider 'provider-b'");
    }

    @Test
    void aRefusalThatLostItsDetailFailsNamingIt() {
        final String refused = Recorded.without("task-start-refused.json", "detail");

        assertThatThrownBy(() -> LiveTaskSteps.notStarted(78, refused, SHOWN))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no detail");
    }

    @Test
    void aStartThatAnsweredNoJsonStartedNothing() {
        // A start cut by its timeout prints nothing on standard output.
        assertThat(LiveTaskSteps.task("")).isEmpty();
        assertThat(LiveTaskSteps.notStarted(124, "", SHOWN))
                .contains("exit 124")
                .contains("no JSON");
    }

    @Test
    void theStateDirectoryIsTheFolderOfTheSidecarFile() {
        assertThat(
                        LiveTaskSteps.stateOf(
                                Recorded.parsed(
                                        "{\"sidecar\":\"/run/user/1000/porelo/porelo-live_live/sidecar.json\"}")))
                .isEqualTo("/run/user/1000/porelo/porelo-live_live");
    }

    @Test
    void aSidecarThatNamesNoJsonFileFailsNamingTheField() {
        // The field is the sidecar file's path; a folder or nothing is a changed contract, not a
        // state.
        for (final String sidecar : new String[] {"/run/user/1000/porelo/porelo-live_live", ""}) {
            assertThatThrownBy(
                            () ->
                                    LiveTaskSteps.stateOf(
                                            Recorded.parsed("{\"sidecar\":\"" + sidecar + "\"}")))
                    .as("sidecar %s", sidecar)
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("sidecar");
        }
    }

    @Test
    void aStartThatExitedZeroAndAnsweredNoJsonFailsShowingWhatItPrinted() {
        assertThatThrownBy(() -> LiveTaskSteps.container(0, "container porelo-live_live\n", SHOWN))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("container porelo-live_live");
        assertThat(LiveTaskSteps.container(124, "", SHOWN))
                .as("a start that failed answers nothing, and its exit says why")
                .isEmpty();
    }

    @Test
    void aRefusalsDetailIsShownWithItsSecretsHidden() {
        final String refused =
                Recorded.answer("task-start-refused.json")
                        .replace("refuses the provider 'provider-b'", "refuses " + SECRET);

        assertThat(
                        LiveTaskSteps.notStarted(
                                78, refused, text -> text.replace(SECRET, "<value of KEY>")))
                .contains("<value of KEY>")
                .doesNotContain(SECRET);
    }

    @Test
    void readsTheStartedTaskAloneAndNoneOfARefusal() {
        assertThat(LiveTaskSteps.container(0, Recorded.answer("task-start.json"), SHOWN))
                .contains("porelo-live_live");
        assertThat(LiveTaskSteps.container(78, Recorded.answer("task-start-refused.json"), SHOWN))
                .isEmpty();
        assertThatThrownBy(
                        () ->
                                LiveTaskSteps.container(
                                        0, Recorded.without("task-start.json", "task"), SHOWN))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no task");
    }

    @Test
    void leavesAPlaceholderForTheContainersShellAndPassesItsValueAsAVariable() {
        final String command =
                LiveTaskSteps.execCommand(
                        "porelo-live-1",
                        "pi --model \"${PORELO_E2E_MODEL}\" 'say hi'",
                        Map.of("PORELO_E2E_MODEL", "z-ai/glm'5"));

        assertThat(command)
                .startsWith(
                        "timeout 300 podman exec --user agent --env 'PORELO_E2E_MODEL=z-ai/glm'\\''5'")
                .contains(" 'porelo-live-1' sh -c ")
                .as("the value must not be pasted into the script")
                .contains("${PORELO_E2E_MODEL}");
    }

    @Test
    void refusesToPutASecretOnPodmansCommandLine() {
        final World world = new World();
        world.remember("PORELO_E2E_OPENROUTER_API_KEY", SECRET);
        world.task(new World.Task("porelo-live-1", null, ""));

        assertThatThrownBy(
                        () ->
                                new LiveTaskSteps(world)
                                        .theTasksContainerRuns(
                                                "echo ${PORELO_E2E_OPENROUTER_API_KEY}"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("would be on a command line")
                .hasMessageNotContaining(SECRET);
    }

    @Test
    void theLogListingNeverCarriesTheSecret() {
        assertThat(LiveTaskSteps.logListing("/run/user/1000/porelo/tasks/live-1"))
                .contains("'/run/user/1000/porelo/tasks/live-1'")
                .contains("base64 -w0")
                .doesNotContain(SECRET);
    }

    @Test
    void findsASecretSplitAcrossALineBreakInOneFile() {
        final World world = new World();
        world.remember("KEY", SECRET);
        final Map<String, String> files = new LinkedHashMap<>();
        files.put(
                "/state/repository.log",
                "request POST /v1\nauth "
                        + SECRET.substring(0, 10)
                        + "\n"
                        + SECRET.substring(10)
                        + "\n");
        files.put("/state/vault.log", "request POST /v1\n");

        assertThat(LiveTaskSteps.leaks(files, text -> world.contains("KEY", text)))
                .as("line by line, the split value is invisible - which is why the check exists")
                .isEmpty();
        assertThat(LiveTaskSteps.leaks(files, text -> world.containsAcrossLines("KEY", text)))
                .containsExactly("/state/repository.log");
    }

    @Test
    void neverJoinsTwoFilesIntoOneValue() {
        final World world = new World();
        world.remember("KEY", SECRET);
        final Map<String, String> files = new LinkedHashMap<>();
        files.put("/state/a.log", "x " + SECRET.substring(0, 10));
        files.put("/state/b.log", SECRET.substring(10) + " y");

        assertThat(LiveTaskSteps.leaks(files, text -> world.containsAcrossLines("KEY", text)))
                .isEmpty();
    }

    @Test
    void decodesTheListingWhateverTheFilesContain() {
        final Base64.Encoder encoder = Base64.getEncoder();
        final String listing =
                encoder.encodeToString("/state/odd name.log".getBytes(StandardCharsets.UTF_8))
                        + "\t"
                        + encoder.encodeToString(
                                "line one\n\tline two\n".getBytes(StandardCharsets.UTF_8))
                        + "\n";

        assertThat(LiveTaskSteps.files(listing))
                .containsExactly(Map.entry("/state/odd name.log", "line one\n\tline two\n"));
    }

    @Test
    void readsThatAgentsRowAndNotTheFirstInstallsLine() {
        final String supplyChain =
                """
                NAME         BINARY           LABEL                  FROM
                agent-a      agent-a          Agent A                /usr/lib/porelo/agents/porelo-agent-a
                             installs: 2.1.267
                               /usr/local/bin/agent-a
                agent-b      agent-b          Agent B                /usr/lib/porelo/agents/porelo-agent-b
                             installs: 18.1.16
                pi           pi               Pi                     /usr/lib/porelo/agents/porelo-agent-pi
                             installs: nothing
                """;

        assertThat(LiveTaskSteps.installs(supplyChain, "agent-b")).contains("18.1.16");
        assertThat(LiveTaskSteps.installs(supplyChain, "agent-a")).contains("2.1.267");
        assertThat(LiveTaskSteps.installs(supplyChain, "pi"))
                .as("'nothing' is not a version")
                .isEmpty();
        assertThat(LiveTaskSteps.installs(supplyChain, "absent"))
                .as("an agent the machine does not have")
                .isEmpty();
    }

    @Test
    void findsAComponentsVersionNestedInsideAnother() {
        final String bill =
                "{\"bomFormat\":\"CycloneDX\",\"components\":[{\"name\":\"adapter\",\"version\":\"1\"},"
                        + "{\"name\":\"porelo-agent-pi-tree\",\"version\":\"1\",\"components\":"
                        + "[{\"name\":\"pi-coding-agent\",\"version\":\"0.85.1\"}]}]}";

        assertThat(LiveTaskSteps.versionIn(bill, "pi-coding-agent")).contains("0.85.1");
        assertThat(LiveTaskSteps.versionIn(bill, "agent-a-code")).isEmpty();
    }

    @Test
    void readsTheBrokersLogInTheTasksOwnStateDirectory() {
        assertThat(LiveTaskSteps.brokerCommand("/run/user/1000/porelo/tasks/live 1"))
                .isEqualTo("grep -m 4 '^request ' '/run/user/1000/porelo/tasks/live 1/vault.log'");
    }

    @Test
    void aStartThatNamedItsContainerAndThenFailedHasNotStarted() {
        // The container was enough: a start that named it and then failed passed every step after
        // it.
        final String started = Recorded.answer("task-start.json");

        assertThat(LiveTaskSteps.notStarted(1, started, SHOWN)).contains("exit 1");
        assertThat(LiveTaskSteps.notStarted(0, started, SHOWN)).isNull();
    }
}
