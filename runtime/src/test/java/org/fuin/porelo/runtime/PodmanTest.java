package org.fuin.porelo.runtime;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.AppArmorProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for {@link Podman}. */
class PodmanTest {

    private static final Project PROJECT =
            Project.builder()
                    .name("uc")
                    .description("Ultimate Container")
                    .securityClass(SecurityClass.GUARDED)
                    .baseImage("ubuntu:24.04")
                    .imageSnippet(null)
                    .build();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final Podman podman = new Podman(runner);

    private final PodmanSessions sessions = sessionsOf(podman);

    /** What was run, but for the question for which runtime a container was made. */
    private List<Command> withoutTheQuestion() {
        return runner.invocations().stream()
                .filter(command -> !command.arguments().contains("{{.OCIRuntime}}"))
                .toList();
    }

    /** The sessions of a runtime, with the argument lists they build. */
    private static PodmanSessions sessionsOf(final Podman runtime) {
        return (PodmanSessions) runtime.sessions();
    }

    // Harm: a removal tells of hundreds of files that Porelo put into the container itself.
    @Test
    void theCountOfWhatATaskAddedLeavesOutTheFoldersNamed() {
        runner.answering(
                "diff",
                "A /workspace\nA /workspace/one\nA /workspace-of-mine\nC /run\nA /run/porelo\n"
                        + "A /opt/tool\n");

        assertThat(podman.addedPaths("porelo-uc-1", List.of("/workspace", "/run/porelo")))
                .hasValue(2);
        assertThat(podman.addedPaths("porelo-uc-1", List.of())).hasValue(5);
    }

    @Test
    void asksPodmanWhereAContainerReachesTheHost() {

        // Both answers are podman's: pasta's, and the host's own LAN address without it, where a
        // start is refused.
        runner.answering(
                "run",
                "127.0.0.1\tlocalhost\n"
                        + "169.254.1.2\thost.containers.internal host.docker.internal\n");
        assertThat(podman.hostAddressFromContainer("ubuntu:24.04")).contains("169.254.1.2");

        runner.answering("run", "10.1.0.194\thost.containers.internal host.docker.internal\n");
        assertThat(podman.hostAddressFromContainer("ubuntu:24.04")).contains("10.1.0.194");
    }

    @Test
    void asksWithoutTheImagesEntrypointAndWithNothingATaskIsDenied() {

        // The image is the project's own, asked before any hook of Porelo's is there: its
        // entrypoint would run in place of cat, and make a good machine look as if it had no pasta.
        podman.hostAddressFromContainer("ubuntu:24.04");

        assertThat(runner.only("run --rm").describe())
                .isEqualTo(
                        "podman run --rm --entrypoint= --http-proxy=false --cap-drop=ALL"
                                + " --security-opt=no-new-privileges ubuntu:24.04 cat /etc/hosts");
    }

    @Test
    void answersNothingRatherThanGuessingWhenTheNameIsAbsent() {

        // The caller refuses the start. Returning a wrong address silently would firewall the gate
        // off with a hanging push as the only symptom.
        runner.answering("run", "127.0.0.1\tlocalhost\n");
        assertThat(podman.hostAddressFromContainer("ubuntu:24.04")).isEmpty();
    }

    @Test
    void startsAContainerWithPorelosOwnNetworkConfiguration(@TempDir Path directory) {

        // The mapping that lets the git gate bind loopback. On 'start' and nowhere else: podman
        // builds the pasta command line there, and setting it on 'create' does nothing at all.
        final Path configuration = directory.resolve("containers.conf");
        new Podman(runner, "podman", configuration).start("porelo-uc-1");

        assertThat(runner.only("start").environment())
                .containsEntry(LoopbackMapping.VARIABLE, configuration.toString());
        assertThat(configuration).content().contains("--map-host-loopback");
    }

    @Test
    void leavesPodmansConfigurationAloneWhenThereIsNoneToApply() {

        podman.start("porelo-uc-1");

        // Scoped on purpose: the operator's other containers must not gain a route to their own
        // loopback because Porelo is installed.
        assertThat(runner.only("start").environment()).doesNotContainKey(LoopbackMapping.VARIABLE);
    }

    @Test
    void asksWherePodmanKeepsTheLayersOfItsImages() {
        runner.answering("info", "/home/alice/storage/overlay\n");

        assertThat(podman.layers()).contains(java.nio.file.Path.of("/home/alice/storage/overlay"));
        assertThat(podman.host().orElseThrow().running())
                .contains(java.nio.file.Path.of("/home/alice/storage/overlay"));
        assertThat(runner.lines().getLast()).contains("{{.Store.RunRoot}}");
    }

    @Test
    void asksHowPodmanConnectsARootlessContainer() {

        // Decides whether a task may start: podman ignores a pasta option under slirp4netns
        // without saying so, and the symptom would be a push that hangs.
        runner.answering("info", "pasta\n");
        assertThat(podman.rootlessNetworkCmd()).contains("pasta");

        final FakeCommandRunner silent = new FakeCommandRunner();
        silent.answering("info", "");
        assertThat(new Podman(silent).rootlessNetworkCmd()).isEmpty();
        assertThat(new Podman(silent).layers()).isEmpty();
    }

    @Test
    void refusesAPodmanTooOldToKeepThePromises() {

        // podman 4 has no pasta, so the host's loopback cannot be mapped into a container and a
        // task could not reach its git gate. Ubuntu 24.04 LTS ships 4.9.3 in universe and a
        // stable release never changes major version, so this is refused rather than degraded.
        runner.answering("version", "4.9.3");
        assertThat(podman.unsupportedVersion())
                .get()
                .asString()
                .contains("4.9.3")
                .contains("podman 5 or newer");

        final FakeCommandRunner five = new FakeCommandRunner();
        five.answering("version", "5.8.1");
        assertThat(new Podman(five).unsupportedVersion()).isEmpty();

        // A version that cannot be read is not one that can be trusted to be new enough.
        final FakeCommandRunner odd = new FakeCommandRunner();
        odd.answering("version", "podman-next");
        assertThat(new Podman(odd).unsupportedVersion()).get().asString().contains("podman-next");
    }

    @Test
    void saysWhyPodmanFailedRatherThanThatItDoesNotAnswer() {

        // podman ran and exited non-zero, and the one sentence that says why is what it wrote to
        // standard error. Reporting "does not answer" for every failure alike dropped exactly that.
        final FakeCommandRunner failing = new FakeCommandRunner();
        failing.failing("version", 125, "Error: cannot set up namespace\nsecond line\n");
        assertThat(new Podman(failing).unsupportedVersion())
                .get()
                .asString()
                .contains("exit 125")
                .contains("cannot set up namespace")
                .doesNotContain("second line")
                .doesNotContain("does not answer");

        // Nothing on standard error is said too, rather than left as a dangling colon.
        final FakeCommandRunner mute = new FakeCommandRunner();
        mute.failing("version", 1, "");
        assertThat(new Podman(mute).unsupportedVersion())
                .get()
                .asString()
                .contains("exit 1")
                .contains("nothing on standard error");
    }

    @Test
    void readsTheVersionInAnExplicitFormat() {

        runner.answering("version", "5.7.0");

        assertThat(podman.version()).isEqualTo("5.7.0");
        // Scraping the default table would break on the next podman release.
        assertThat(runner.only("version").describe()).contains("--format");
    }

    @Test
    void theImageTheGateAsksWithIsLoadedWithinTheLimitToo() {

        runner.failing("image exists", 1, "").timingOut("build");

        assertThatThrownBy(() -> podman.hostAddressFromContainer("ubuntu:24.04"))
                .as("a stalled registry is not taken for a container without an answer")
                .isInstanceOf(ContainerException.class);
    }

    @Test
    void createsAContainerWithTheSecurityFlagsThatAreNotNegotiable() {

        podman.create(
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc")
                        .command("sleep", "infinity"));

        final String line = runner.only("create").describe();
        assertThat(line)
                .contains("--security-opt no-new-privileges")
                .contains("--cap-drop ALL")
                .contains("--init")
                // Not 'pasta:<options>': that discards podman's own pasta defaults, and the
                // measured result was open egress with the ruleset still loaded.
                .contains("--network private");
    }

    @Test
    void passesAnnotationsThroughSoTheHooksCanSeeThem() {

        podman.create(
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc")
                        .annotation("org.fuin.porelo.sidecar", "/run/user/1000/porelo/x.json"));

        assertThat(runner.only("create").describe())
                .contains("--annotation org.fuin.porelo.sidecar=/run/user/1000/porelo/x.json");
    }

    @Test
    void pointsTheContainerAtPorelosOwnResolver() {

        podman.create(
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc").resolver("127.0.0.1"));

        assertThat(runner.only("create").describe()).contains("--dns 127.0.0.1");
    }

    @Test
    void passesAnEnvironmentVariableToTheContainerWithoutPuttingItInTheArguments() {

        // An argument list is world-readable and an environment is not, so podman is told the name
        // and left to copy the value out of its own environment. Measured with real podman: the
        // value arrives byte for byte, spaces and padding included.
        podman.create(
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc")
                        .environment("PROVIDER_A_API_KEY", "porelo_pt_phantom"));

        assertThat(runner.only("create").describe())
                .contains("--env PROVIDER_A_API_KEY")
                .doesNotContain("porelo_pt_phantom");
        assertThat(runner.only("create").environment())
                .containsEntry("PROVIDER_A_API_KEY", "porelo_pt_phantom");
    }

    @Test
    void keepsAValueOutOfTheArgumentsOfAnAgentRunToo() {

        // The second exposure: the agent is started with 'podman exec', once per run, and the
        // phantom token was on that command line as well.
        podman.commands()
                .ask(
                        "porelo-uc-shell-1",
                        Map.of("PROVIDER_A_API_KEY", "porelo_pt_phantom"),
                        List.of("printenv", "PROVIDER_A_API_KEY"));

        assertThat(runner.only("exec").describe())
                .contains("--env PROVIDER_A_API_KEY")
                .doesNotContain("porelo_pt_phantom");
        assertThat(runner.only("exec").environment())
                .containsEntry("PROVIDER_A_API_KEY", "porelo_pt_phantom");
    }

    @Test
    void namesEveryVariableItCarries() {

        // Naming without carrying is the dangerous half: podman passes nothing at all for a name it
        // cannot resolve, so the container would come up missing a variable rather than failing,
        // and an agent missing its endpoint quietly uses its own.
        final ContainerDescription specification =
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc")
                        .environment("ONE", "first")
                        .environment("TWO", "second");

        podman.create(specification);

        assertThat(runner.only("create").environment())
                .containsOnlyKeys(specification.environment().keySet().toArray(String[]::new));
    }

    @Test
    void relabelsVolumesForSelinux() {

        podman.create(
                new ContainerDescription("porelo-uc-shell-1", "porelo/uc")
                        .volume(
                                Path.of("/home/tester/src"),
                                "/workspace",
                                ContainerDescription.Volume.Purpose.HAND_IN));

        // Without ':Z' the mount is unreadable on an enforcing host.
        assertThat(runner.only("create").describe()).contains("/home/tester/src:/workspace:Z");
    }

    @Test
    void reportsAMissingContainerAsEmptyRatherThanFailing() {

        runner.failing("inspect", 125, "no such container");

        assertThat(podman.idOf("porelo-uc-shell-1")).isEmpty();
    }

    @Test
    void whetherMemoryEndedAStoppedContainerIsOnlyWhatPodmanSaid() {
        // Harm: a task a person stopped is said to have run out of memory, or the other way round.
        final String asked = "inspect --format {{.State.OOMKilled}} porelo-uc-shell-1";
        runner.answering(asked, "true\n");
        assertThat(podman.endedForMemory("porelo-uc-shell-1")).contains(true);

        runner.answering(asked, "false\n");
        assertThat(podman.endedForMemory("porelo-uc-shell-1")).contains(false);

        runner.answering(asked, "<no value>\n");
        assertThat(podman.endedForMemory("porelo-uc-shell-1")).as("no answer to read").isEmpty();

        runner.failing(asked, 125, "no such container");
        assertThat(podman.endedForMemory("porelo-uc-shell-1")).as("it is gone").isEmpty();
    }

    @Test
    void readsAContainersProcessesByTheWordsOfEach() {

        runner.answering(
                "top porelo-uc-shell-1 args",
                "COMMAND\nsleep infinity\n/usr/bin/node /usr/local/bin/agent -p go\n\n");

        assertThat(podman.processes("porelo-uc-shell-1"))
                .contains(
                        List.of(
                                List.of("sleep", "infinity"),
                                List.of("/usr/bin/node", "/usr/local/bin/agent", "-p", "go")));
    }

    @Test
    void aProcessTableThatIsNotOneOrIsRefusedSaysNothing() {

        // Empty, not "no process": a caller reads that as nothing running.
        runner.answering("top porelo-uc-shell-1 args", "");
        assertThat(podman.processes("porelo-uc-shell-1")).isEmpty();

        runner.failing("top porelo-uc-shell-1 args", 125, "no such container");
        assertThat(podman.processes("porelo-uc-shell-1")).isEmpty();
    }

    @Test
    void theProcessOfAMarkIsTheOneTheMarkWasReadWith() {

        runner.answering("State.Pid", "48213 a1b2c3");
        final long started = 100;
        final Podman marking =
                new Podman(runner)
                        .recognizing(name -> "a1b2c3")
                        .startedBy(pid -> java.util.Optional.of(started));

        final org.fuin.porelo.runtime.container.RunMark mark =
                marking.containers().markOf("porelo-uc-shell-1").orElseThrow();

        assertThat(marking.processOf(mark))
                .contains(new org.fuin.porelo.runtime.container.TaskPid(48213, started));
        assertThat(marking.processOf(new org.fuin.porelo.runtime.container.RunMark("other")))
                .as("a mark of another form names no process")
                .isEmpty();
    }

    @Test
    void treatsAStoppedContainersZeroPidAsNoRun() {

        // podman reports 0 for a created-but-not-running container. A mark of that would have a
        // caller enter the namespaces of process 0.
        runner.answering("State.Pid", "0 a1b2c3");

        assertThat(
                        new Podman(runner)
                                .recognizing(name -> "a1b2c3")
                                .containers()
                                .markOf("porelo-uc-shell-1"))
                .isEmpty();
    }

    @Test
    void listsOnlyContainersPoreloCreated() {

        runner.answering("ps", "porelo-uc-shell-1\nsome-other-container\nporelo-uc-build-2\n");

        assertThat(podman.poreloContainers())
                .containsExactly("porelo-uc-shell-1", "porelo-uc-build-2");
    }

    @Test
    void leavesALoginContainerOutOfTheTaskList() {

        // Reported from the test machine: 'porelo vault login' left a container behind and it
        // showed up as a task, which has a workspace, a gate and a clearance that a login has none
        // of. It stays in poreloContainers(), which is what a cleanup sweeps.
        runner.answering(
                "ps",
                "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\n"
                        + "porelo-login-1788886971400\tExited (0) 2 minutes ago\t1700000000\t1700000100\n");

        assertThat(podman.poreloTasks())
                .extracting(ContainerSummary::name)
                .containsExactly("porelo-uc-shell-1");
    }

    @Test
    void readsTheProjectAndClassOffTheContainerItself() {

        // Both used to come only from a sidecar in $XDG_RUNTIME_DIR, which the system destroys when
        // the user's last session ends - so after a reboot every surviving task listed "-" for
        // both. A label lives and dies with the container, which is the right lifetime. The fields
        // podman fills in for '{{index .Labels "..."}}', which is what the format asks for. An
        // earlier version parsed '{{.Labels}}' as 'k=v,k=v' - a shape podman never emits; it
        // renders Go's 'map[a:b c:d]'. The parser and this fixture agreed with each other and with
        // nothing else, and every task listed no project on a real machine.
        runner.answering("ps", "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");

        assertThat(podman.poreloTasks())
                .singleElement()
                .satisfies(
                        task -> {
                            assertThat(task.project()).isEqualTo("uc");
                            assertThat(task.securityClass()).isEqualTo("guarded");
                        });
    }

    @Test
    void answersNothingForAContainerCarryingNoLabels() {

        // Created by a Porelo that did not write them. The sidecar is still the fallback, so this
        // must be absent rather than an empty string that would win over it. podman leaves the
        // field empty for a label the container does not carry.
        runner.answering("ps", "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\t\n");

        assertThat(podman.poreloTasks())
                .singleElement()
                .satisfies(
                        task -> {
                            assertThat(task.project()).isNull();
                            assertThat(task.securityClass()).isNull();
                        });
    }

    @Test
    void asksPodmanForEachLabelRatherThanParsingItsMap() {

        // The fix for the above, and the thing worth pinning: other labels on the container -
        // buildah's, the image's, anything the operator added - cannot affect the answer, because
        // podman is asked for one value by name instead of handing over its whole map to parse.
        runner.answering("ps", "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\toffline\n");
        podman.poreloTasks();

        assertThat(runner.only("ps").describe())
                .contains("{{index .Labels \"org.fuin.porelo.project\"}}")
                .contains("{{index .Labels \"org.fuin.porelo.class\"}}")
                .as("the whole map is never asked for, so its format cannot be got wrong")
                .doesNotContain("{{.Labels}}");
    }

    @Test
    void removalToleratesAContainerThatIsAlreadyGone() {

        runner.failing("stop", 125, "no such container");
        runner.failing("rm", 125, "no such container");

        // Cleanup runs on the way out. A container that has vanished is the desired state.
        assertThat(podman.remove("porelo-uc-shell-1"))
                .as("a container already gone is no refusal")
                .isNull();

        assertThat(runner.lines())
                .filteredOn(line -> !line.contains("inspect"))
                .containsExactly(
                        "podman stop --time 5 porelo-uc-shell-1",
                        "podman rm --force porelo-uc-shell-1");
    }

    @Test
    void aRemovalTheRuntimeRefusesSaysWhichOfItsKnownReasons() {

        runner.failing(
                "rm",
                2,
                "time=\"2026\" level=warning msg=\"retrying\"\n"
                        + "Error: cannot remove container abc as it is running: container state"
                        + " improper\n");

        assertThat(podman.remove("porelo-uc-shell-1"))
                .as("the caller says why the container is still there")
                .isEqualTo("the runtime refused its removal, exit 2: container state improper");
    }

    @Test
    void aRemovalRefusalNeverRepeatsWhatTheRuntimePrinted() {

        // The runtime's text is not Porelo's: what it prints may carry anything a container held.
        runner.failing("rm", 125, "Error: oci runtime said Bearer sk-live-4711 was refused\n");

        assertThat(podman.remove("porelo-uc-shell-1"))
                .as("only Porelo's own words, never the runtime's line")
                .isEqualTo("the runtime refused its removal, exit 125")
                .doesNotContain("sk-live-4711");
    }

    @Test
    void buildsTheAttachCommandWithoutRunningIt() {

        final List<String> arguments = sessions.attachArguments("porelo-uc-shell-1", "/bin/bash");

        assertThat(arguments)
                .containsExactly(
                        "podman",
                        "exec",
                        "--user",
                        "agent",
                        "--interactive",
                        "--tty",
                        "--env",
                        "BASH_ENV=",
                        "--env",
                        "ENV=",
                        "porelo-uc-shell-1",
                        "sh",
                        "-c",
                        Podman.FIRST_TO_GO,
                        "sh",
                        "/bin/bash");
        assertThat(withoutTheQuestion()).isEmpty();
    }

    @Test
    void namesTheTaskInTheShellPrompt() {

        // A container hostname says nothing about which task it is, and an operator with several
        // shells open has no other way to tell them apart.
        final String line =
                String.join(
                        " ",
                        sessions.attachArguments(
                                "box", "/bin/bash", "agent-cli", "myproject/shell"));

        assertThat(line).contains("myproject/shell");
        assertThat(line).contains("PS1=");
    }

    @Test
    void restoresTheTerminalBeforeHandingOver() {

        // The agent draws a full-screen interface; without this the shell that follows inherits raw
        // mode and the alternate screen, and the operator's display is scrambled.
        final String line =
                String.join(" ", sessions.attachArguments("box", "/bin/bash", "agent-cli", "p/t"));

        assertThat(line).contains("1049l");
        assertThat(line).contains("stty sane");

        // Reported from the machine: the shell WAS running and did not look like it - the last
        // output at the bottom, the cursor at the top, and nothing responding where somebody was
        // typing. Three of these were missing.
        assertThat(line)
                // The scrolling region a full-screen app sets. Left in place it confines every
                // later line to a band, which is what made the session look hung.
                .contains("[r")
                // Autowrap, or long lines overwrite themselves instead of wrapping.
                .contains("?7h")
                // Mouse reporting: left on, clicking types escape sequences into the shell.
                .contains("?1000l")
                // And the screen is cleared, because leaving the alternate screen restores a cursor
                // position that an agent which never entered it never saved - the screen only, as
                // at the start: 'clear' erased the scrollback, where the conversation is kept.
                .doesNotContain("clear")
                .doesNotContain("3J");
        assertThat(line.substring(line.indexOf("stty sane"))).contains("\\033[H\\033[2J");
    }

    @Test
    void leavesTheTerminalAloneWhenNoAgentRuns() {

        // The negative case: with no full-screen program there is nothing to restore, and emitting
        // escape sequences into a fresh shell is noise.
        final String line =
                String.join(" ", sessions.attachArguments("box", "/bin/bash", null, "p/t"));

        assertThat(line).doesNotContain("stty sane");
        assertThat(line).contains("PS1=");
    }

    @Test
    void passesTheOperatorsTerminalWhenTheContainerCanResolveIt() {

        // Measured on 2026-09-12: 'podman exec -t' invents TERM=xterm and passes nothing else,
        // whatever the operator is actually sitting at. Everything inside then renders in eight
        // colours.
        runner.answering("podman exec --user agent box infocmp xterm-256color", "");
        final Podman probing =
                new Podman(
                        runner,
                        "podman",
                        null,
                        name -> "TERM".equals(name) ? "xterm-256color" : null);

        assertThat(sessionsOf(probing).terminalFor("box"))
                .containsExactly("--env", "TERM=xterm-256color");
    }

    @Test
    void fallsBackWhenTheContainerHasNeverHeardOfTheTerminal() {

        // The reason the container is asked at all. The base image carries ncurses' base set and
        // nothing else - no alacritty, no xterm-kitty, no foot - and sending one of those names to
        // a container that cannot look it up is worse than saying nothing: a program that cannot
        // resolve its terminal falls back further than xterm would have.
        runner.failing("podman exec --user agent box infocmp alacritty", 1, "");
        runner.answering("podman exec --user agent box infocmp xterm-256color", "");
        final Podman probing =
                new Podman(
                        runner, "podman", null, name -> "TERM".equals(name) ? "alacritty" : null);

        assertThat(sessionsOf(probing).terminalFor("box"))
                .containsExactly("--env", "TERM=" + PodmanSessions.FALLBACK_TERMINAL);
    }

    @Test
    void saysNothingWhenTheContainerCannotResolveEitherName() {

        // An image with a terminfo set smaller than ncurses' base. Leaving podman's own TERM in
        // place is the honest answer; naming something it does not have is not.
        runner.failing("podman exec --user agent box infocmp alacritty", 1, "");
        runner.failing("podman exec --user agent box infocmp xterm-256color", 1, "");
        final Podman probing =
                new Podman(
                        runner, "podman", null, name -> "TERM".equals(name) ? "alacritty" : null);

        assertThat(sessionsOf(probing).terminalFor("box")).isEmpty();
    }

    @Test
    void aTerminalThatCanDoNothingIsNotPassedOn() {

        // TERM=dumb is what a pipe and a build log say. Passing it on would tell the agent to
        // render nothing at all, which is worse than podman's guess.
        final Podman probing =
                new Podman(runner, "podman", null, name -> "TERM".equals(name) ? "dumb" : null);

        assertThat(sessionsOf(probing).terminalFor("box")).isEmpty();
        assertThat(runner.invocations()).as("and it did not even ask").isEmpty();
    }

    @Test
    void colourSupportRidesAlongBecauseItNamesNoTerminfoEntry() {

        runner.answering("podman exec --user agent box infocmp xterm-256color", "");
        final Podman probing =
                new Podman(
                        runner,
                        "podman",
                        null,
                        name ->
                                switch (name) {
                                    case "TERM" -> "xterm-256color";
                                    case "COLORTERM" -> "truecolor";
                                    default -> null;
                                });

        assertThat(sessionsOf(probing).terminalFor("box"))
                .containsExactly("--env", "TERM=xterm-256color", "--env", "COLORTERM=truecolor");
    }

    @Test
    void theContainerIsAskedOncePerContainerRatherThanPerAttach() {

        // Attaching, leaving and attaching again is the ordinary way to use this, and the answer
        // cannot change while the container lives.
        runner.answering("podman exec --user agent box infocmp xterm-256color", "");
        final Podman probing =
                new Podman(
                        runner,
                        "podman",
                        null,
                        name -> "TERM".equals(name) ? "xterm-256color" : null);

        final PodmanSessions attaching = sessionsOf(probing);
        attaching.terminalFor("box");
        attaching.terminalFor("box");

        assertThat(withoutTheQuestion()).hasSize(1);
    }

    @Test
    void buildingTheArgumentsStillRunsNothing() {

        // The builders are handed straight to exec(), and the test above this one pins why the
        // asking is separate: a builder that ran a command would make every caller pay for a round
        // trip whether a person's terminal was on the other end or not.
        sessions.attachArguments(
                "box", List.of("/bin/bash"), List.of("--env", "TERM=xterm-256color"));
        sessions.attachArguments("box", "/bin/bash", "agent-cli", "p/t", List.of());

        assertThat(withoutTheQuestion()).isEmpty();
    }

    @Test
    void theTerminalArgumentsGoBeforeTheContainerName() {

        // podman reads them as options of 'exec'; after the container name they would be arguments
        // of the program instead, which is a different and very confusing failure.
        assertThat(
                        sessions.attachArguments(
                                "box",
                                List.of("/bin/bash"),
                                List.of("--env", "TERM=xterm-256color")))
                .containsExactly(
                        "podman",
                        "exec",
                        "--user",
                        "agent",
                        "--interactive",
                        "--tty",
                        "--env",
                        "TERM=xterm-256color",
                        "--env",
                        "BASH_ENV=",
                        "--env",
                        "ENV=",
                        "box",
                        "sh",
                        "-c",
                        Podman.FIRST_TO_GO,
                        "sh",
                        "/bin/bash");
    }

    @Test
    void theAgentStartsAtTheTopOfTheTerminal() {

        // Reported on 2026-09-12: starting a task prints two dozen lines - the token, the gate,
        // every reachable host - and the agent then drew its full-screen interface into the middle
        // of them. Two programs sharing one screen, and neither of them wrong.
        final String script =
                String.join(
                        " ",
                        sessions.attachArguments("box", "/bin/bash", "agent-cli", null, List.of()));

        assertThat(script).contains("\\033[H\\033[2J");
        assertThat(script.indexOf("\\033[H\\033[2J"))
                .as("cleared before the agent runs, not after")
                .isLessThan(script.indexOf("agent-cli"));
    }

    @Test
    void clearingTheScreenKeepsTheScrollback() {

        // ESC[3J erases the scrollback and is what 'clear' sends on a modern terminfo. The launch
        // report carries the gate URL and what the container may reach, and once the agent owns the
        // screen, scrolling back is the only way to read it.
        final String script =
                String.join(
                        " ",
                        sessions.attachArguments("box", "/bin/bash", "agent-cli", null, List.of()));

        assertThat(script).doesNotContain("[3J");
    }

    @Test
    void aShellWithNoAgentIsNotCleared() {

        // Nothing has drawn over the report yet, and clearing it would take away the only copy of
        // what was just printed for no gain at all.
        final String script =
                String.join(
                        " ", sessions.attachArguments("box", "/bin/bash", null, null, List.of()));

        assertThat(script).doesNotContain("[2J");
    }

    @Test
    void anUnattendedRunNeverGetsAnInteractiveStdin() {

        // Measured against the shipped agents on 2026-09-12: two BLOCK at startup when stdin
        // is an open pipe - one sat in 'readPipedInput' past 150 s, pi produced nothing for 180 s -
        // and both run normally with stdin closed. Without '-i' podman attaches nothing to the
        // container's stdin, so the agent sees it closed.
        //
        // This is one flag away from an unattended task that hangs forever, and it would look like
        // a task that is WORKING: the agent's own "still starting" lines keep the log growing, so
        // the one signal anything outside can see says it is fine.
        final List<String> arguments =
                commands(podman)
                        .executeArguments(
                                "box",
                                java.util.Map.of("PROVIDER_A_API_KEY", "x"),
                                List.of("agent-a", "-p", "do it"));

        assertThat(arguments).doesNotContain("--interactive").doesNotContain("-i");
        assertThat(arguments).doesNotContain("--tty").doesNotContain("-t");
        assertThat(arguments).startsWith("podman", "exec");
    }

    // Harm: a relay outside the task's profile cannot reach the screen, or root's reaches more.
    @Test
    void aRelayIsAnAgentsRunWithItsInputKeptOpen() {
        final List<String> run =
                commands(podman).executeArguments("box", java.util.Map.of(), ViewScreen.relay());
        final List<String> relay = commands(podman).relayArguments("box", ViewScreen.relay());

        assertThat(relay).containsOnlyOnce("--interactive").doesNotContain("--tty");
        assertThat(relay.stream().filter(each -> !"--interactive".equals(each)))
                .as("the same user, profile and container as an agent's run")
                .containsExactlyElementsOf(run);
    }

    @Test
    void theWindowsShellSaysWhenItEndedRatherThanBeingGuessedAt() {

        // Why the shell says so rather than tmux alone deciding: not a race - measured on the
        // Ubuntu VM on 2026-09-12, has-session answered "gone" on the first probe every time - but
        // the direction of failure. A container that cannot be asked has no session either, and
        // that answer alone would remove a task; tmux only vetoes.
        final String script = PodmanSessions.attachScript("/bin/bash", "agent-cli", "p/t");

        assertThat(script)
                .as("cleared when the window starts, so it describes THIS session")
                .startsWith("rm -f " + Containerfile.SESSION_ENDED);
        assertThat(script)
                .as("written after the shell returns")
                .endsWith("/bin/bash -l; : > " + Containerfile.SESSION_ENDED);
    }

    @Test
    void theWindowsShellSaysHowItsAgentEndedThoughAShellFollows(@TempDir final Path directory)
            throws Exception {
        // Harm: a session whose agent the kernel killed looks as one the person left.
        assertThat(endedIn(directory, System.getenv("PATH")))
                .matches("137 [0-9-]{10}T[0-9:]{8}[.][0-9]+Z");
    }

    /** Harm: an image whose small date prints no fraction leaves no readable end at all. */
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-14T09:00:00.%NZ", ""})
    void anImageWhoseDateKnowsNoFractionGivesAnEndInWholeSeconds(
            final String fraction, @TempDir final Path directory) throws Exception {
        final Path date = Files.createDirectory(directory.resolve("bin")).resolve("date");
        Files.writeString(
                date,
                "#!/bin/sh\ncase \"$*\" in\n*%N*) echo '"
                        + fraction
                        + "' ;;\n*) echo 2026-11-14T09:00:00Z ;;\nesac\n");
        assertThat(date.toFile().setExecutable(true)).isTrue();

        assertThat(endedIn(directory, date.getParent() + ":" + System.getenv("PATH")))
                .isEqualTo("137 2026-11-14T09:00:00Z");
    }

    /** What a window's script writes down of an agent that was killed. */
    private static String endedIn(final Path directory, final String path) throws Exception {
        final Path ended = directory.resolve("agent-ended");
        final String script =
                PodmanSessions.attachScript("true", "sh -c 'kill -9 $$'", null)
                        .replace(Containerfile.AGENT_ENDED, ended.toString())
                        .replace(
                                Containerfile.SESSION_ENDED,
                                directory.resolve("session-ended").toString());
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/bash", "-c", script)
                        .redirectErrorStream(true)
                        .redirectOutput(directory.resolve("shown").toFile());
        builder.environment().put("PATH", path);
        final Process window = builder.start();

        assertThat(window.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        return Files.readString(ended);
    }

    @Test
    void anAttachedStartRunsThroughNoLoginShell() {

        // A login shell reads ~/.profile, which the agent owns: a variable an agent wrote there
        // was what its next start ran with.
        final List<String> arguments =
                sessions.attachArguments("box", "/bin/bash", "agent-cli", "p/t", List.of());

        assertThat(arguments).doesNotContain("-lc").containsSubsequence("box", "/bin/bash", "-c");
    }

    @Test
    void everyStartIsToldToReadNoStartFileWhateverTheContainerSays() {

        // A non-interactive bash reads the file BASH_ENV names, sh the one ENV names: set empty
        // before the container name, so neither names one the agent wrote.
        final List<List<String>> starts =
                List.of(
                        commands(podman)
                                .executeArguments(
                                        "box",
                                        Map.of("PROVIDER_A_API_KEY", "x"),
                                        List.of("agent-cli")),
                        sessions.sessionArguments("box", "agent-cli", List.of()),
                        sessions.attachArguments("box", List.of("/bin/bash"), List.of()),
                        sessions.attachArguments(
                                "box", "/bin/bash", "agent-cli", "p/t", List.of()));

        for (final List<String> start : starts) {
            assertThat(start.subList(0, start.indexOf("box")))
                    .as(String.join(" ", start))
                    .containsSubsequence("--env", "BASH_ENV=", "--env", "ENV=");
        }
    }

    @Test
    void anAgentsOwnCommandRunsAsTheAgentInsideTheTasksProfileAndIsWaitedForNoLongerThanItsLimit() {
        // Outside the profile it would reach what the task itself may not.
        podman.confining("porelo-task")
                .commands()
                .askAsRun("box", List.of("/opt/take", "a line"), java.time.Duration.ofSeconds(3));

        final Command run = runner.invocations().getLast();
        assertThat(run.arguments())
                .containsSubsequence("--user", "agent", "box")
                .containsSubsequence(PodmanSessions.ENTER, "porelo-task", "/opt/take", "a line")
                .doesNotContain("--interactive");
        assertThat(run.timeout()).isEqualTo(java.time.Duration.ofSeconds(3));
    }

    @Test
    void theShellIsNotExecdOrNothingCouldRunAfterIt() {

        // 'exec' replaces the process, so the marker could never be written. This is the one line
        // that makes the mechanism work and the one an optimisation would put back.
        assertThat(PodmanSessions.attachScript("/bin/bash", null, null))
                .doesNotContain("exec /bin/bash");
    }

    @Test
    void aContainerThatCannotBeAskedCountsAsNotFinished() {

        // Absence keeps the task. A killed session, a crashed container and a container that cannot
        // be reached all look the same from here, and all of them must keep work rather than
        // discard it.
        runner.failing("test -f", 1, "");

        assertThat(sessions.ended("box")).isFalse();
    }

    @Test
    void aMarkerMeansTheWorkIsOverOnceTmuxHasNoSessionEither() {
        runner.answering("test -f", "");
        runner.failing("has-session", 1, "can't find session: porelo");

        assertThat(sessions.ended("box"))
                .as("the shell returned and no window of the session lives")
                .isTrue();
    }

    @Test
    void aSecondWindowThatLivesKeepsTheTask() {

        // The first window's shell wrote the marker, but a second window keeps the session.
        runner.answering("test -f", "");
        runner.answering("has-session", "");

        assertThat(sessions.ended("box"))
                .as("a window of the session still lives, so the session has not ended")
                .isFalse();
    }

    @Test
    void aSessionThatCannotBeExecutedIntoIsNotTakenForGone() {
        runner.answering("test -f", "");
        runner.failing("has-session", 125, "Error: cannot exec into container");

        assertThat(sessions.ended("box"))
                .as("podman exec's own failure says nothing about the session")
                .isFalse();
    }

    @Test
    void aSessionThatCannotBeAskedIsNotTakenForGone() {
        runner.answering("test -f", "");
        runner.timingOut("has-session");

        assertThat(sessions.ended("box"))
                .as("a wedged tmux, timed out by the runner, keeps the task")
                .isFalse();
    }

    @Test
    void tmuxIsGivenAShortTimeToAnswer() {
        runner.failing("has-session", 1, "");

        sessions.state("box");

        assertThat(runner.only("has-session").timeout())
                .as("a wedged tmux holds an attach's end only briefly")
                .isEqualTo(PodmanSessions.SESSION_PROBE);
    }

    @Test
    void withoutAMarkerTmuxIsNeverAsked() {
        runner.failing("test -f", 1, "");

        assertThat(sessions.ended("box")).as("no marker, no end").isFalse();
        assertThat(runner.lines())
                .as("the marker alone decides when it is missing")
                .noneMatch(line -> line.contains("has-session"));
    }

    @Test
    void tellsALiveSessionFromAGoneOneAndFromOneThatCannotBeAsked() {
        runner.answering("has-session", "");
        assertThat(sessions.state("box"))
                .as("exit 0")
                .isEqualTo(org.fuin.porelo.runtime.container.SessionState.ALIVE);

        runner.failing("has-session", 1, "no server running on /run/porelo-tmux/tmux");
        assertThat(sessions.state("box"))
                .as("exit 1")
                .isEqualTo(org.fuin.porelo.runtime.container.SessionState.GONE);

        for (final int code : new int[] {2, 125, 126, 127}) {
            runner.failing("has-session", code, "");
            assertThat(sessions.state("box"))
                    .as("exit %d", code)
                    .isEqualTo(org.fuin.porelo.runtime.container.SessionState.UNKNOWN);
        }
    }

    @org.junit.jupiter.api.Test
    void aLabelWithAQuoteStaysTheLabelAndNothingMore() {

        // Put between single quotes as it came: a quote in it ended the string, and what followed
        // ran in the task's window. Safe only while every name is checked upstream.
        final String script =
                PodmanSessions.attachScript("/bin/bash", null, "p/t'; touch /tmp/owned; '");

        assertThat(script)
                .contains(
                        "export PORELO_PROMPT="
                                + ShellWords.quote(java.util.List.of("p/t'; touch /tmp/owned; '")));
    }

    @Test
    void readsTheLastLinesOfATasksTerminalWithoutAttaching() {

        // A tile's console for work in a terminal: the session's own history, read by tmux, nobody
        // attached.
        runner.answering("capture-pane", "older\n$ make test\n\u001b[32mok\u001b[0m\n\n\n");

        final org.fuin.porelo.runtime.container.Screen screen = sessions.screen("box", 2, true);

        assertThat(screen.live()).isTrue();
        assertThat(screen.lines())
                .as("the last two, without the blank screen below them")
                .containsExactly("$ make test", "\u001b[32mok\u001b[0m");
        assertThat(runner.only("capture-pane").arguments())
                .containsSubsequence(
                        "exec",
                        "--user",
                        "root",
                        "box",
                        "tmux",
                        "-S",
                        Containerfile.TMUX_SOCKET,
                        "capture-pane",
                        "-p",
                        "-J",
                        "-e",
                        "-S",
                        "-2",
                        "-t",
                        Containerfile.SESSION);
    }

    @Test
    void readsPlainTextUnlessAskedForTheEscapes() {
        runner.answering("capture-pane", "plain\n");

        sessions.screen("box", 5, false);

        assertThat(runner.only("capture-pane").arguments()).doesNotContain("-e");
    }

    @Test
    void aTaskWithoutATerminalSessionShowsNothingAndSaysSo() {
        runner.failing("capture-pane", 1, "can't find session: porelo");

        final org.fuin.porelo.runtime.container.Screen screen = sessions.screen("box", 5, false);

        assertThat(screen.live()).isFalse();
        assertThat(screen.lines()).isEmpty();
    }

    @Test
    void typesALineIntoATasksSessionLiterallyThenEnter() {

        // Literal, so nothing in the line is read as a key name; Enter on its own, as the key.
        assertThat(sessions.type("box", "A message waits; read it")).isTrue();

        assertThat(runner.invocations())
                .extracting(command -> String.join(" ", command.arguments()))
                .anySatisfy(
                        line ->
                                assertThat(line)
                                        .contains(
                                                "exec --user root box tmux -S /run/porelo-tmux/tmux send-keys -t "
                                                        + Containerfile.SESSION
                                                        + " -l A message waits; read it"))
                .anySatisfy(
                        line ->
                                assertThat(line)
                                        .endsWith(
                                                "send-keys -t "
                                                        + Containerfile.SESSION
                                                        + " Enter"));
    }

    /** What Porelo recorded when it made its tasks: name to the id podman gave back. */
    private static final java.util.Map<String, String> RECORDED =
            java.util.Map.of("porelo-p-real", "a1b2c3");

    private Podman recording() {
        return new Podman(runner).recognizing(RECORDED::get);
    }

    @Test
    void aTaskNameWithoutARecordHasNoIdAndNothingIsAsked() {

        // A start refused before it made anything cleaned up after itself by asking for the
        // container's id: the task had no record, so asking threw "is no task Porelo made", and
        // that replaced the refusal - over the socket every early refusal arrived as Failed with
        // this sentence instead of its own.
        assertThat(recording().idOf("porelo-p-never-made")).isEmpty();
        assertThat(runner.invocations()).as("podman is not asked about it").isEmpty();
    }

    @Test
    void aTaskIsListedOnlyWhenItsLiveIdIsTheOnePoreloRecorded() {

        // 2026-10-04: "Porelo must not pick running containers by their name. Anybody could start
        // such a container and Porelo would think it is its own." A label says only what its
        // creator wrote.
        runner.answering(
                "ps",
                "porelo-p-real\tUp 1 minute\t\t\tp\tguarded\t\t\ta1b2c3\n"
                        + "porelo-p-fake\tUp 1 minute\t\t\tp\tguarded\t\t\tffff00\n"
                        + "porelo-p-swapped\tUp 1 minute\t\t\tp\tguarded\t\t\tffff01\n");

        assertThat(recording().poreloTasks())
                .extracting(ContainerSummary::name)
                .containsExactly("porelo-p-real");
    }

    @Test
    void aContainerCreatedAndNeverStartedIsListedByItsRecordedIdAndOnlyByIt() {

        // A start refused by the hook leaves a container that never ran, with Go's zero time for
        // both instants; dropped from the listing, 'task remove' could not reach it. Without a
        // record it is dropped like any container merely named like a task.
        runner.answering(
                "ps",
                "porelo-p-real\tCreated\t-62135596800\t-62135596800\tp\tguarded\t\t\ta1b2c3\n"
                        + "porelo-p-unrecorded\tCreated\t-62135596800\t-62135596800\tp\tguarded"
                        + "\t\t\tffff02\n");

        assertThat(recording().poreloTasks())
                .singleElement()
                .satisfies(
                        task -> {
                            assertThat(task.name()).isEqualTo("porelo-p-real");
                            assertThat(task.running()).as("it never ran").isFalse();
                        });
    }

    @Test
    void everyActOnATaskGoesToTheContainerPoreloRecordedNeverToItsName() {
        final Podman podman = recording();

        podman.stop("porelo-p-real");
        podman.commands().ask("porelo-p-real", java.util.Map.of(), java.util.List.of("true"));
        sessionsOf(podman).type("porelo-p-real", "line");

        assertThat(runner.invocations())
                .allSatisfy(
                        command ->
                                assertThat(command.arguments())
                                        .doesNotContain("porelo-p-real")
                                        .contains("a1b2c3"));
    }

    @Test
    void aTaskNamePoreloHasNoRecordOfIsActedOnByNothing() {
        assertThatThrownBy(() -> recording().stop("porelo-p-fake"))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("porelo-p-fake")
                .hasMessageContaining("no task Porelo made");
        assertThat(sessionsOf(recording()).screen("porelo-p-fake", 5, false).live()).isFalse();
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aRunPastItsLimitIsSaidToHaveTimedOutSoItsCallerEndsTheAgent(@TempDir Path directory)
            throws Exception {
        // Ending the podman exec client leaves the agent running in its container; the caller
        // must tell a passed limit from any other failure to stop it there.
        final Path podman = directory.resolve("podman");
        Files.writeString(podman, "#!/bin/sh\nexec sleep 30\n");
        podman.toFile().setExecutable(true);
        System.setProperty(Podman.NAMED, podman.toString());
        try {
            assertThatThrownBy(
                            () ->
                                    new Podman(runner)
                                            .commands()
                                            .execute(
                                                    "porelo-p-fake",
                                                    Map.of(),
                                                    List.of("agent"),
                                                    directory.resolve("task.log"),
                                                    java.time.Duration.ofMillis(300),
                                                    null))
                    .isInstanceOfSatisfying(
                            RunTimedOut.class,
                            ex ->
                                    assertThat(ex.limit())
                                            .isEqualTo(java.time.Duration.ofMillis(300)));
        } finally {
            System.clearProperty(Podman.NAMED);
        }
    }

    @Test
    void aRunsClientKeepsItsExitCodeAndStillEndsWithIt(@TempDir Path directory) throws Exception {
        // Whoever settles the run once its waiter is gone has nothing else to read its end from.
        final Path podman = directory.resolve("podman");
        Files.writeString(podman, "#!/bin/sh\necho \"ran $TOKEN\"\nexit 7\n");
        podman.toFile().setExecutable(true);
        final Path exit = directory.resolve("it's $(here).exit");
        final List<ProcessHandle> clients = new java.util.ArrayList<>();
        System.setProperty(Podman.NAMED, podman.toString());
        try {
            final org.fuin.porelo.runtime.container.CommandOutcome outcome =
                    new Podman(runner)
                            .commands()
                            .execute(
                                    "porelo-p-fake",
                                    Map.of("TOKEN", "handed on"),
                                    List.of("agent"),
                                    directory.resolve("task.log"),
                                    java.time.Duration.ofSeconds(30),
                                    new org.fuin.porelo.runtime.container.RunClient(
                                            exit, clients::add, () -> false));

            assertThat(outcome)
                    .as("the waiter's code")
                    .isEqualTo(new org.fuin.porelo.runtime.container.CommandOutcome.Ended(7));
        } finally {
            System.clearProperty(Podman.NAMED);
        }
        assertThat(exit).content().isEqualTo("7\n");
        assertThat(directory.resolve("task.log")).content().isEqualTo("ran handed on\n");
        assertThat(clients).hasSize(1);
    }

    @Test
    void aRunsCommandLineHoldsNoValueOfItsEnvironment(@TempDir Path directory) {
        assertThat(
                        PodmanCommands.clientArguments(
                                "porelo-p-fake",
                                Map.of("TOKEN", "s3cret"),
                                new org.fuin.porelo.runtime.container.RunClient(
                                        directory.resolve("exit"), process -> {}, () -> false),
                                commands(podman)
                                        .executeArguments(
                                                "porelo-p-fake",
                                                Map.of("TOKEN", "s3cret"),
                                                List.of("agent"))))
                .noneMatch(argument -> argument.contains("s3cret"))
                .contains("TOKEN");
    }

    @Test
    void aVariableTheShellWouldDropStartsTheClientWithoutIt(@TempDir Path directory) {
        // Dropped, the name on the command line would hand the container nothing.
        assertThat(
                        PodmanCommands.clientArguments(
                                "porelo-p-fake",
                                Map.of("A.B", "x"),
                                new org.fuin.porelo.runtime.container.RunClient(
                                        directory.resolve("exit"), process -> {}, () -> false),
                                List.of("podman", "exec")))
                .containsExactly("podman", "exec");
    }

    @Test
    void aRunPastItsTimeEndsItsClientBehindTheShellAndKeepsNoExitCode(@TempDir Path directory)
            throws Exception {
        final Path podman = directory.resolve("podman");
        Files.writeString(podman, "#!/bin/sh\necho $$ >\"$0.pid\"\nexec sleep 30\n");
        podman.toFile().setExecutable(true);
        final Path exit = directory.resolve("exit");
        System.setProperty(Podman.NAMED, podman.toString());
        try {
            assertThatThrownBy(
                            () ->
                                    new Podman(runner)
                                            .commands()
                                            .execute(
                                                    "porelo-p-fake",
                                                    Map.of(),
                                                    List.of("agent"),
                                                    directory.resolve("task.log"),
                                                    java.time.Duration.ofSeconds(2),
                                                    new org.fuin.porelo.runtime.container.RunClient(
                                                            exit, process -> {}, () -> false)))
                    .isInstanceOf(RunTimedOut.class);
        } finally {
            System.clearProperty(Podman.NAMED);
        }
        final long pid = Long.parseLong(Files.readString(directory.resolve("podman.pid")).strip());
        final java.util.Optional<ProcessHandle> client = ProcessHandle.of(pid);
        if (client.isPresent()) {
            try {
                client.get().onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
            } finally {
                client.get().destroyForcibly();
            }
        }
        assertThat(exit).as("its limit ended it, not itself").doesNotExist();
    }

    /** What an agent's start is wrapped in where the task profile holds, after the container. */
    private static List<String> entering(List<String> command) {
        final List<String> wrapped =
                new java.util.ArrayList<>(List.of("sh", "-c", PodmanSessions.ENTER, "porelo-task"));
        wrapped.addAll(command);
        return wrapped;
    }

    @Test
    void putsAnAgentRunIntoTheTaskProfileWhereItHolds() {

        // The task profile may connect only to a socket Porelo bound, and the agent must be in it
        // before its first instruction runs.
        final List<String> arguments =
                commands(podman.confining("porelo-task"))
                        .executeArguments(
                                "box", Map.of("PROVIDER_A_API_KEY", "x"), List.of("agent-a", "-p"));

        assertThat(arguments.subList(arguments.indexOf("box") + 1, arguments.size()))
                .isEqualTo(Podman.firstToGo(List.of(), entering(List.of("agent-a", "-p"))));
    }

    // Harm: an agent keeps porelod's own low score, and the kernel ends porelod in its place.
    @Test
    void everyAgentAndSessionStartsThroughTheShellThatMakesItFirstToGo() {
        final List<List<String>> starts =
                List.of(
                        commands(podman).executeArguments("box", Map.of(), List.of("agent-a")),
                        sessions.sessionArguments("box", "agent-cli", List.of()),
                        sessions.attachArguments("box", List.of("/bin/bash"), List.of()),
                        sessions.attachArguments(
                                "box", "/bin/bash", "agent-cli", "p/t", List.of()));

        for (final List<String> start : starts) {
            assertThat(start.subList(start.indexOf("box") + 1, start.indexOf("box") + 5))
                    .as(String.join(" ", start))
                    .containsExactly("sh", "-c", Podman.FIRST_TO_GO, "sh");
        }

        sessions.start("box", "/bin/bash", "agent-cli", "p/t");
        assertThat(runner.invocations().getLast().arguments())
                .as("a session started for nobody at a terminal")
                .containsSubsequence("box", "sh", "-c", Podman.FIRST_TO_GO, "sh");
    }

    // Harm: an agent whose definition names such a variable starts without its token or address.
    @Test
    void aVariableTheShellWouldDropStartsTheCommandWithoutIt() {
        assertThat(commands(podman).executeArguments("box", Map.of("A.B", "x"), List.of("agent-a")))
                .endsWith("ENV=", "box", "agent-a");
        assertThat(
                        sessions.attachArguments(
                                "box",
                                List.of("/bin/bash"),
                                List.of("--env", "TERM=xterm", "--env", "A.B=x")))
                .endsWith("ENV=", "box", "/bin/bash");
        assertThat(
                        sessions.attachArguments(
                                "box", List.of("/bin/bash"), List.of("--env", "TERM=a.b=c")))
                .as("a value is no name")
                .contains(Podman.FIRST_TO_GO);
    }

    @Test
    void theShellRaisesTheScoreAndBecomesTheCommandAsItWasGiven() throws Exception {
        final Process process =
                new ProcessBuilder(
                                Podman.firstToGo(
                                        List.of(),
                                        List.of(
                                                "sh",
                                                "-c",
                                                "echo $$; cat /proc/self/oom_score_adj;"
                                                        + " printf '<%s>' \"$@\"; exit 7",
                                                "name",
                                                "a b",
                                                "",
                                                "$HOME *\n'\"")))
                        .redirectErrorStream(true)
                        .start();

        assertThat(new String(process.getInputStream().readAllBytes(), UTF_8))
                .as("its own process, its score, and each argument byte for byte")
                .isEqualTo(process.pid() + "\n300\n<a b><><$HOME *\n'\">");
        assertThat(process.waitFor()).as("its exit code").isEqualTo(7);
    }

    @Test
    void wrapsOnlyForAProcessWearingPlainPorelo(@TempDir Path directory) throws Exception {
        final Path proc = directory.resolve("proc");
        final Path sys = directory.resolve("sys");
        final Path enabled = sys.resolve("module/apparmor/parameters/enabled");
        Files.createDirectories(enabled.getParent());
        Files.writeString(enabled, "Y\n");
        final Path loaded =
                sys.resolve("kernel/security/apparmor/policy/profiles/porelo-task.8/name");
        Files.createDirectories(loaded.getParent());
        Files.writeString(loaded, "porelo-task\n");
        final Path feature = sys.resolve("kernel/security/apparmor/features/network/af_unix");
        Files.createDirectories(feature.getParent());
        Files.writeString(feature, "yes\n");
        final Path current = proc.resolve("self/attr/apparmor/current");
        Files.createDirectories(current.getParent());
        final Path thread = proc.resolve("thread-self/attr/apparmor/current");
        Files.createDirectories(thread.getParent());
        Files.writeString(thread, "porelo (unconfined)\n");
        final AppArmorProfile profile = AppArmorProfile.at(proc, sys);

        for (final String label : List.of("porelo//&unconfined", "unconfined")) {
            Files.writeString(current, label + "\n");
            final Podman outside = podman.confining(profile.taskProfile());

            assertThat(commands(outside).executeArguments("box", Map.of(), List.of("agent")))
                    .as("%s must reach Porelo's own sockets without the wrapper", label)
                    .isEqualTo(commands(podman).executeArguments("box", Map.of(), List.of("agent")))
                    .doesNotContain(PodmanSessions.ENTER);
            assertThat(sessionsOf(outside).attachArguments("box", List.of("/bin/bash"), List.of()))
                    .as("an attached shell must follow the same confinement decision for %s", label)
                    .isEqualTo(sessions.attachArguments("box", List.of("/bin/bash"), List.of()));
        }

        Files.writeString(current, "porelo (unconfined)\n");
        assertThat(
                        commands(podman.confining(profile.taskProfile()))
                                .executeArguments("box", Map.of(), List.of("agent")))
                .as("plain porelo serves sockets that porelo-task permits")
                .containsSubsequence(
                        "box", "sh", "-c", PodmanSessions.ENTER, "porelo-task", "agent");
    }

    @Test
    void putsEveryAttachedStartIntoTheTaskProfileWhereItHolds() {

        // The session's tmux server runs the agent, and a shell attached to a task runs among the
        // agent's files: both are what the agent controls.
        final Podman confined = podman.confining("porelo-task");
        final List<List<String>> starts =
                List.of(
                        sessionsOf(confined).sessionArguments("box", "agent-cli", List.of()),
                        sessionsOf(confined)
                                .attachArguments("box", List.of("/bin/bash"), List.of()),
                        sessionsOf(confined)
                                .attachArguments(
                                        "box", "/bin/bash", "agent-cli", "p/t", List.of()));

        for (final List<String> start : starts) {
            assertThat(start.subList(start.indexOf("box") + 5, start.indexOf("box") + 9))
                    .as(String.join(" ", start))
                    .containsExactly("sh", "-c", PodmanSessions.ENTER, "porelo-task");
        }
    }

    @Test
    void entersTheProfileByTheThreadsOwnAttributeAndThenRunsTheCommandUnchanged() {

        // The profile is an argument, never text in the script; and the command is "$@", so a
        // word in it is never read by this shell.
        assertThat(PodmanSessions.ENTER)
                .contains("> /proc/self/attr/apparmor/exec")
                .contains("&& exec \"$@\"")
                .doesNotContain("porelo-task");
    }

    @Test
    void leavesEveryStartAsItWasWhereTheProfileDoesNotHold() {
        final Podman unconfined = podman.confining(null);

        assertThat(commands(unconfined).executeArguments("box", Map.of(), List.of("agent-a", "-p")))
                .isEqualTo(
                        commands(podman)
                                .executeArguments("box", Map.of(), List.of("agent-a", "-p")))
                .doesNotContain(PodmanSessions.ENTER);
        assertThat(sessionsOf(unconfined).sessionArguments("box", "agent-cli", List.of()))
                .isEqualTo(sessions.sessionArguments("box", "agent-cli", List.of()));
    }

    @Test
    void leavesPorelosOwnExecsAsTheyAre() {

        // tee, mkdir and chmod are Porelo's, run for a moment and gone; the plan leaves them out.
        final Podman confined = podman.confining("porelo-task");

        assertThat(files(confined).writeFileArguments("box", "/a/b"))
                .isEqualTo(files(podman).writeFileArguments("box", "/a/b"));
        assertThat(files(confined).makeParentArguments("box", "/a/b"))
                .isEqualTo(files(podman).makeParentArguments("box", "/a/b"));
        assertThat(files(confined).setModeArguments("box", "/a/b", "0644"))
                .isEqualTo(files(podman).setModeArguments("box", "/a/b", "0644"));
        assertThat(commands(confined).asRootArguments("box", List.of("chmod", "0644", "/a")))
                .isEqualTo(commands(podman).asRootArguments("box", List.of("chmod", "0644", "/a")));
    }

    @Test
    void keepsTheTaskProfileWhenItLearnsTheRecordedTasks() {
        final Podman confined = podman.confining("porelo-task").recognizing(name -> null);

        assertThat(commands(confined).executeArguments("box", Map.of(), List.of("agent")))
                .containsSubsequence(
                        "box", "sh", "-c", PodmanSessions.ENTER, "porelo-task", "agent");
    }

    /**
     * Runs what a start runs in the container on this machine, against a tmux that logs what it is
     * asked and answers whether a session is there, and a stat that answers for every path as
     * {@code owned} says unless {@code agents} names the path.
     */
    private Started startedAgainst(Path dir, boolean live, String agents) throws Exception {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path log = dir.resolve("tmux.log");
        write(
                bin.resolve("tmux"),
                "printf '%s\\n' \"$*\" >> '"
                        + log
                        + "'\ncase \"$*\" in *has-session*) exit "
                        + (live ? 0 : 1)
                        + " ;; esac\nexit 0\n");
        // The container's root makes the server's directory; here nothing is made.
        write(bin.resolve("mkdir"), "exit 0\n");
        write(bin.resolve("chmod"), "exit 0\n");
        write(
                bin.resolve("stat"),
                "for f do :; done\ncase \"$f\" in '"
                        + agents
                        + "') echo '1001 644' ;; *) echo '0 755' ;; esac\n");
        final List<String> start = sessions.sessionArguments("box", "agent-cli", List.of());
        // Through a shell, so the command is found on the PATH given here, as in the container.
        final List<String> command =
                new java.util.ArrayList<>(List.of("/bin/sh", "-c", "exec \"$@\"", "start"));
        final Path lock = dir.resolve("start.lock");
        start.subList(start.indexOf("box") + 1, start.size()).stream()
                .map(
                        each ->
                                each.replace(
                                        Containerfile.TMUX_DIRECTORY + "/start.lock",
                                        lock.toString()))
                .forEach(command::add);
        final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        final Process process = builder.start();
        final String said = new String(process.getInputStream().readAllBytes(), UTF_8);
        final int exit = process.waitFor();
        if (Files.exists(lock)) {
            // Whoever holds it until the session stands has looked for the last time.
            new ProcessBuilder("flock", lock.toString(), "true").start().waitFor();
        }
        // How often it looked for the session it waits for is no matter.
        final List<String> asked =
                Files.exists(log)
                        ? Files.readAllLines(log).stream().distinct().toList()
                        : List.of();
        return new Started(exit, said, asked);
    }

    private record Started(int exit, String said, List<String> asked) {}

    private static void write(Path file, String body) throws java.io.IOException {
        Files.writeString(file, "#!/bin/sh\n" + body);
        file.toFile().setExecutable(true);
    }

    @Test
    void aStartThatFindsNoSessionClearsTheServerBeforeItsNewSession(@TempDir Path dir)
            throws Exception {

        // Only a new server reads Porelo's configuration and podman's environment, so a start
        // that finds no session ends the one that is there, by its socket, before it begins. The
        // first window leaves root through the drop.
        final Started started = startedAgainst(dir, false, "");
        assertThat(started.exit()).as(started.said()).isZero();
        assertThat(started.asked())
                .containsExactly(
                        "-S /run/porelo-tmux/tmux has-session -t porelo",
                        "-S /run/porelo-tmux/tmux kill-server",
                        "-S /run/porelo-tmux/tmux -f "
                                + Containerfile.TMUX_CONF
                                + " new-session -A -s porelo "
                                + Containerfile.AS_AGENT
                                + " agent-cli");
    }

    @Test
    void aStartThatFindsALiveSessionJoinsItAndKeepsItsServer(@TempDir Path dir) throws Exception {

        // Attach and resume join what runs there; ending its server would end the task's work.
        final Started started = startedAgainst(dir, true, "");
        assertThat(started.exit()).as(started.said()).isZero();
        assertThat(started.asked())
                .containsExactly(
                        "-S /run/porelo-tmux/tmux has-session -t porelo",
                        "-S /run/porelo-tmux/tmux -f "
                                + Containerfile.TMUX_CONF
                                + " new-session -A -s porelo "
                                + Containerfile.AS_AGENT
                                + " agent-cli");
    }

    @Test
    void aStartRefusesAConfigurationTheAgentCouldWrite(@TempDir Path dir) throws Exception {

        // The root server reads it: a file, or a directory on its path, the agent could write
        // would let it set what the next server starts with. No server is asked anything.
        for (final String path :
                List.of(
                        Containerfile.TMUX_CONF,
                        Containerfile.REQUIRED_TMUX_CONF,
                        Containerfile.AS_AGENT,
                        "/etc/porelo",
                        "/etc",
                        Containerfile.TMUX_DIRECTORY)) {
            final Path each = Files.createDirectories(dir.resolve(path.replace('/', '_')));
            final Started started = startedAgainst(each, false, path);
            assertThat(started.exit()).as(path).isNotZero();
            assertThat(started.said()).contains("porelo: " + path + " is not root's alone");
            assertThat(started.asked()).as(path).isEmpty();
        }
    }

    @Test
    void onlyAPathThatIsRootsAloneIsTakenAndNoLink(@TempDir Path dir) throws Exception {

        // The real stat: a file anyone may write is refused, whoever owns it; so is a link.
        final Path open = Files.writeString(dir.resolve("open.conf"), "");
        Files.setPosixFilePermissions(
                open, java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-rw-"));
        final Path link = Files.createSymbolicLink(dir.resolve("link.conf"), Path.of("/"));

        assertThat(owned("/")).isZero();
        assertThat(owned(open.toString())).isNotZero();
        assertThat(owned(link.toString())).isNotZero();
    }

    private static int owned(String path) throws Exception {
        final Process process =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                PodmanSessions.ROOT_ALONE + "\nporelo_owned \"$1\"",
                                "owned",
                                path)
                        .redirectErrorStream(true)
                        .start();
        process.getInputStream().readAllBytes();
        return process.waitFor();
    }

    @Test
    void theSessionStartsAsRootAndEveryOtherAttachAsTheAgent() {
        assertThat(sessions.sessionArguments("box", null, List.of()))
                .containsSubsequence("exec", "--user", "root", "--interactive", "--tty");
        assertThat(sessions.attachArguments("box", List.of("sh")))
                .containsSubsequence("exec", "--user", "agent", "--interactive", "--tty");
    }

    @Test
    void everyReadAndKeystrokeGoesToPorelosOwnServerAsRoot() {

        // Only the container's root reaches the server's socket.
        runner.answering("capture-pane", "plain\n");
        sessions.screen("box", 5, false);
        sessions.type("box", "a line");
        sessions.enter("box");
        sessions.askSession("box", "has-session", "-t", Containerfile.SESSION);

        assertThat(runner.invocations())
                .extracting(command -> String.join(" ", command.arguments()))
                .filteredOn(line -> line.contains("tmux"))
                .hasSize(5)
                .allSatisfy(
                        line ->
                                assertThat(line)
                                        .contains(
                                                "exec --user root box tmux -S /run/porelo-tmux/tmux "));
    }

    @Test
    void anAskAndAnAgentRunBothExecAsTheAgentAndNeverAsRoot() {

        // Porelo runs git in a workspace the agent writes through these two; as the container's
        // root, a hook, filter or credential helper the agent planted would run with more rights
        // than the agent has.
        podman.commands().ask("box", Map.of(), List.of("git", "status"));

        assertThat(runner.only("exec").arguments())
                .containsSubsequence("exec", "--user", Podman.AGENT_USER)
                .doesNotContain(Podman.ROOT_USER);
        assertThat(commands(podman).executeArguments("box", Map.of(), List.of("git", "status")))
                .containsSubsequence("podman", "exec", "--user", Podman.AGENT_USER)
                .doesNotContain(Podman.ROOT_USER);
    }

    @Test
    void noExecAsRootRunsGit() throws java.io.IOException {

        // The root execs are Porelo's own: tmux, the pinned-binary check, the trust store, hand-in
        // moves and the screen writer. The one place a git runs is the agent's exec.
        final List<String> code = new java.util.ArrayList<>();
        for (final String file : List.of("Podman", "PodmanCommands", "PodmanFiles")) {
            code.addAll(
                    Files.readAllLines(
                            Path.of("src/main/java/org/fuin/porelo/runtime/" + file + ".java"),
                            UTF_8));
        }
        final List<String> lines =
                code.stream()
                        .map(String::strip)
                        .filter(line -> !line.startsWith("*") && !line.startsWith("//"))
                        .filter(line -> !line.startsWith("/**"))
                        .toList();

        assertThat(lines)
                .as("the source this test reads is Podman's, its commands' and its files'")
                .anyMatch(line -> line.contains("ROOT_USER"));
        assertThat(lines)
                .as("no line of Podman's code names git, so none can be a root exec of it")
                .noneMatch(
                        line ->
                                line.matches(
                                        ".*(\"git\"|\\bgit (push|clone|commit|add|config|-C)).*"));
    }

    @Test
    void readsAFileAsTheAgentThroughItsFixedScriptWithThePathAndTheCountAsArguments() {

        // The script spelled out here, character for character: a change to it, or to where the
        // path and the count go, is a change of what a task shows its person and fails here.
        final String script =
                "p=$1; n=$2; [ -L \"$p\" ] && exit 4; r=$(realpath -e -- \"$p\") || exit 3;"
                        + " [ \"$r\" = \"$p\" ] || exit 4; [ -f \"$p\" ] || exit 5;"
                        + " exec 3< \"$p\" || exit 1; [ -f /proc/self/fd/3 ] || exit 5;"
                        + " exec head -c \"$n\" <&3";

        assertThat(files(podman).readFileArguments("porelo-uc-1", "/workspace/notes.md", 1025L))
                .containsExactly(
                        "exec",
                        "--user",
                        "agent",
                        "porelo-uc-1",
                        "sh",
                        "-c",
                        script,
                        "sh",
                        "/workspace/notes.md",
                        "1025");
    }

    @Test
    void copiesAPathOutOfAContainerWithPodmansOwnCopy() {
        podman.files().copyOut("porelo-uc-1", "/home/agent/.config/example", Path.of("/srv/login"));

        assertThat(runner.only(" cp ").arguments())
                .containsExactly(
                        "podman", "cp", "porelo-uc-1:/home/agent/.config/example", "/srv/login");
    }

    @Test
    void theScriptsASessionStartsWithAreTheOnesPinnedHere() {

        // Pinned by digest, as their text is built from other constants: one character changed in
        // any of them fails here and names each script it changed.
        org.assertj.core.api.SoftAssertions.assertSoftly(
                softly -> {
                    softly.assertThat(sha256(PodmanSessions.SESSION_START))
                            .as("SESSION_START changed")
                            .isEqualTo(
                                    "87df63195de801716d655daab92b7b9e0d26e49c153fe2f4617eb6a446864109");
                    softly.assertThat(sha256(PodmanSessions.ROOT_ALONE))
                            .as("ROOT_ALONE changed")
                            .isEqualTo(
                                    "8d7b5375f88bf0a58cf8d5e664571f64f94daef08f4431aa3de2b3ac7a2b36ec");
                    softly.assertThat(sha256(PodmanSessions.ENTER))
                            .as("ENTER changed")
                            .isEqualTo(
                                    "f3434e5ade2df82ad884dcb5d49fdc821fe9d71cf4fa7666c4bf2850e9cfe877");
                });
    }

    @Test
    void aSessionIsProbedForTenSecondsAndAFileReadForSixty() {
        assertThat(PodmanSessions.SESSION_PROBE).isEqualTo(java.time.Duration.ofSeconds(10));
        assertThat(Podman.READ_TIMEOUT).isEqualTo(java.time.Duration.ofSeconds(60));
    }

    private static String sha256(final String text) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void noPublicMethodHandsOutTheArgumentsOfAnExecOrOfAFileStep() {

        // A caller outside the runtime that holds an exec's arguments runs them its own way; it
        // asks TaskCommands or TaskFiles, which run them and give back a result.
        assertThat(
                        java.util.Arrays.stream(Podman.class.getMethods())
                                .map(java.lang.reflect.Method::getName))
                .as("the public methods of Podman")
                .contains("processOf")
                .doesNotContain(
                        "asRootArguments",
                        "asRootDetachedArguments",
                        "asRootWithInputArguments",
                        "writeFileArguments",
                        "makeParentArguments",
                        "setModeArguments",
                        "readFile");
    }

    private static PodmanCommands commands(final Podman runtime) {
        return (PodmanCommands) runtime.commands();
    }

    private static PodmanFiles files(final Podman runtime) {
        return (PodmanFiles) runtime.files();
    }
}
