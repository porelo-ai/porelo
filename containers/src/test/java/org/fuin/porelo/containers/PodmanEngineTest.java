package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests what podman is really handed, by a program in its place that writes it down. */
class PodmanEngineTest {

    private static final String TASK = TestServer.TASK;

    private static final String ID = "9".repeat(64);

    private static final String HOLDER = "8".repeat(64);

    /** Notes its arguments, environment, input and variables, and prints an answer. */
    private static final String PODMAN =
            """
            #!/bin/sh
            here=%s
            for each in "$@"; do printf '%%s\\n' "$each" >> "$here/arguments"; done
            printf -- '--end--\\n' >> "$here/arguments"
            /usr/bin/env > "$here/environment"
            for each in "$@"; do
                case "$each" in
                    --env-file=*)
                        /bin/cat "${each#--env-file=}" > "$here/variables"
                        /bin/ls -A "$here/own" > "$here/during" ;;
                esac
            done
            case "$1 $2" in
                "secret create") /bin/cat > "$here/input" ;;
                "exec --interactive")
                    if [ -f "$here/notice" ]; then printf 'whole'; /bin/cat "$here/notice" >&2; fi
                    /bin/cat; printf 'last' ;;
                "unshare --rootless-netns")
                    [ "$6" = tables ] && /bin/cat "$here/tables" && exit 126
                    [ "$4" = -f ] && /bin/cat >> "$here/rules" && exit "$(/bin/cat "$here/loads")"
                    /bin/cat "$here/listed"; exit 0 ;;
                "network inspect")
                    name=$(/bin/sed -n 's/^beside-/&/p' "$here/arguments" | /usr/bin/head -n 1)
                    bridge=$(/bin/sed -n 's/^--interface-name=//p' "$here/arguments")
                    printf '{"id":"%%s","name":"%%s","network_interface":"%%s","internal":%%s,"subnets":%%s}' \\
                        "$(/usr/bin/head -n 1 "$here/answer")" "$name" "$bridge" \\
                        "$(/bin/cat "$here/internal")" "$(/bin/cat "$here/subnets")"
                    exit 0 ;;
            esac
            [ -f "$here/code-$1" ] && echo "Error: rootless netns: planted" >&2 && exit "$(/bin/cat "$here/code-$1")"
            [ -f "$here/errors" ] && /bin/cat "$here/errors" >&2
            [ -f "$here/answer" ] && /bin/cat "$here/answer"
            [ -f "$here/code" ] && exit "$(/bin/cat "$here/code")"
            exit 0
            """;

    @TempDir private Path directory;

    private Path folder;

    private final Map<String, String> own =
            new HashMap<>(
                    Map.of(
                            "HOME", "/home/person",
                            "PATH", "/usr/bin:/bin",
                            "CONTAINERS_CONF", "/host/conf",
                            "HTTPS_PROXY", "http://proxy"));

    private PodmanEngine engine;

    @BeforeEach
    void install() throws IOException {
        folder = directory.resolve("own");
        OwnFiles.folder(folder);
        Files.writeString(directory.resolve("podman"), String.format(PODMAN, directory));
        Files.setPosixFilePermissions(
                directory.resolve("podman"), PosixFilePermissions.fromString("rwx------"));
        engine = engine(List.of("--runtime", "/runsc"));
        answer(ID + "\n");
        Files.writeString(directory.resolve("loads"), "0");
        Files.writeString(directory.resolve("listed"), NetworkRuleTest.LISTED);
        Files.writeString(directory.resolve("internal"), "true");
        Files.writeString(
                directory.resolve("subnets"),
                "[{\"subnet\":\"10.89.0.0/24\",\"gateway\":\"10.89.0.1\"}]");
    }

    private PodmanEngine engine(final List<String> gvisor) throws IOException {
        return new PodmanEngine(
                new ProcessCommandRunner(),
                directory.resolve("podman").toString(),
                folder,
                own::get,
                LimitFactors.DEFAULT,
                gvisor,
                name -> Path.of("/usr/sbin", name));
    }

    private void answer(final String text) throws IOException {
        Files.writeString(directory.resolve("answer"), text);
    }

    private void fail(final int code, final String errors) throws IOException {
        Files.writeString(directory.resolve("code"), String.valueOf(code));
        Files.writeString(directory.resolve("errors"), errors);
    }

    private String noted(final String name) throws IOException {
        return Files.readString(directory.resolve(name));
    }

    private List<String> arguments() throws IOException {
        return noted("arguments").lines().toList();
    }

    private static Engine.Creation creation(
            final List<String> command,
            final Map<String, String> variables,
            final boolean gvisor,
            final @Nullable String holder) {
        return new Engine.Creation(
                TASK,
                TestServer.POSTGRES,
                List.of("sh", "a \"b\""),
                command,
                "70:70",
                "/srv",
                variables,
                Map.of("KEY", "secret-1"),
                "porelo-task.slice",
                gvisor,
                holder,
                TestServer.NO_CARRIER,
                gvisor ? null : Path.of("/nowhere/waiting"));
    }

    @Test
    void aContainerHasNoNetworkNoRightsAndNoOptionOfTheBuild() throws Exception {
        assertThat(
                        engine.create(
                                creation(
                                        List.of("--privileged", "-v", "/:/x"),
                                        Map.of(),
                                        false,
                                        null)))
                .isEqualTo(ID);

        final List<String> arguments = arguments();
        assertThat(arguments)
                .contains(
                        "create",
                        "--pull=never",
                        "--network=none",
                        "--volume=/nowhere/carrier:/.porelo:ro,z",
                        "--volume=/nowhere/waiting:/.porelo-go:ro,z",
                        "--cap-drop=ALL",
                        "--cap-add=SETUID,SETGID,DAC_OVERRIDE,CHOWN,SETPCAP,SYS_CHROOT",
                        LOW_PORTS,
                        "--security-opt=no-new-privileges",
                        "--read-only=false",
                        "--image-volume=ignore",
                        "--no-healthcheck",
                        "--restart=no",
                        "--log-driver=k8s-file",
                        "--log-opt=max-size=10mb",
                        "--http-proxy=false",
                        "--cgroup-parent=porelo-task.slice",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        "--secret=secret-1,type=env,target=KEY",
                        "--user=70:70",
                        "--workdir=/srv",
                        "--entrypoint=[\"sh\",\"a \\\"b\\\"\"]")
                .doesNotContain("--runtime", "--security-opt=label=disable");
        assertThat(arguments.stream().filter(each -> each.contains("cap-")))
                .as("no other right is named anywhere")
                .hasSize(2);
        assertThat(arguments.subList(arguments.indexOf(TestServer.POSTGRES), arguments.size()))
                .as("the image ends podman's options, and the command follows it")
                .containsExactly(TestServer.POSTGRES, "--privileged", "-v", "/:/x", "--end--");
    }

    @Test
    void underGvisorAContainerJoinsItsHoldersNetworkAndHasTheTasksRuntime() throws Exception {
        engine.create(creation(List.of(), Map.of(), true, HOLDER));

        final List<String> arguments = arguments();
        assertThat(arguments).startsWith("--runtime", "/runsc");
        assertThat(arguments)
                .contains("--network=container:" + HOLDER)
                .as("gVisor refuses a container with an SELinux label")
                .contains("--security-opt=label=disable");
        assertThat(arguments)
                .as("the setting belongs to the network's own container")
                .doesNotContain("--network=none", LOW_PORTS);
        assertThatThrownBy(
                        () -> engine(List.of()).create(creation(List.of(), Map.of(), true, HOLDER)))
                .as("never made under the standard runtime instead")
                .isInstanceOf(EngineException.class);
    }

    @Test
    void aHolderIsAStandardContainerThatOnlySleeps() throws Exception {
        assertThat(engine.createHolder(TASK, TestServer.TASK_IMAGE, "porelo-task.slice", null))
                .isEqualTo(ID);

        final List<String> arguments = arguments();
        assertThat(arguments)
                .contains(
                        "--network=none",
                        LOW_PORTS,
                        "--cap-drop=ALL",
                        "--cgroup-parent=porelo-task.slice",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        "--entrypoint=[\"sleep\"]")
                .doesNotContain("--runtime", "--security-opt=label=disable")
                .noneMatch(each -> each.startsWith("--volume") || each.startsWith("--cap-add"));
        assertThat(arguments).endsWith(TestServer.TASK_IMAGE, "infinity", "--end--");
    }

    private static final String LOW_PORTS = "--sysctl=net.ipv4.ip_unprivileged_port_start=0";

    private static final Engine.Network NETWORK =
            new Engine.Network(
                    "99cd".repeat(16),
                    "beside-0123456789ab-0123456789abcdef",
                    NetworkRuleTest.BRIDGE,
                    List.of("10.89.0.1"));

    @Test
    void aStandardContainerBehindAHolderKeepsItsRuntimeAndItsLabel() throws Exception {
        engine.create(creation(List.of(), Map.of(), false, HOLDER));

        assertThat(arguments())
                .contains("--network=container:" + HOLDER, "--label=" + PodmanEngine.HOLDER + "=no")
                .doesNotContain("--runtime", "--security-opt=label=disable", LOW_PORTS);
    }

    @Test
    void aHolderIsInItsNetworkUnderEachName() throws Exception {
        engine.createHolder(
                TASK, TestServer.TASK_IMAGE, null, new Engine.Place(NETWORK, List.of("db", "a.b")));

        assertThat(arguments())
                .contains(
                        "--network=" + NETWORK.name() + ":alias=db,alias=a.b",
                        LOW_PORTS,
                        "--label=" + PodmanEngine.HOLDER + "=yes")
                .doesNotContain("--network=none");
        assertThatThrownBy(
                        () ->
                                engine.createHolder(
                                        TASK,
                                        TestServer.TASK_IMAGE,
                                        null,
                                        new Engine.Place(NETWORK, List.of("db,ip=10.0.0.1"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNetworkIsInternalAndHasNamesOfPorelosOwn() throws Exception {
        final Engine.Network made = engine.createNetwork(TASK);

        assertThat(made.id()).isEqualTo(ID);
        assertThat(made.gateways()).containsExactly("10.89.0.1");
        assertThat(arguments())
                .startsWith("network", "create")
                .contains(
                        "--internal",
                        "--driver=bridge",
                        "--interface-name=" + made.bridge(),
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        made.name());
        assertThat(made.bridge()).hasSize(15);
    }

    // Harm: a network that leads outside is used as if it did not.
    @Test
    void aNetworkThatIsNotAsAskedForIsRemoved() throws Exception {
        Files.writeString(directory.resolve("internal"), "false");

        assertThatThrownBy(() -> engine.createNetwork(TASK)).isInstanceOf(EngineException.class);

        assertThat(arguments()).containsSubsequence("network", "create", "network", "rm");
    }

    // Harm: no name server is let through, or one is that nobody named.
    @Test
    void aNetworkWithoutAGatewayIsRemoved() throws Exception {
        for (final String subnets : List.of("null", "[]", "[{\"gateway\":\"example.com\"}]")) {
            Files.writeString(directory.resolve("subnets"), subnets);

            assertThatThrownBy(() -> engine.createNetwork(TASK))
                    .as(subnets)
                    .isInstanceOf(EngineException.class);
        }

        assertThat(arguments().stream().filter("rm"::equals)).hasSize(3);
    }

    // Harm: networks that podman made before it failed pile up beside the bound of a task.
    @Test
    void aNetworkWhoseMakingFailedHalfWayIsRemovedOrNamed() throws Exception {
        fail(125, "Error: network not found");
        assertThatThrownBy(() -> engine.createNetwork(TASK))
                .isInstanceOf(EngineException.class)
                .hasMessageNotContaining("may be left");
        final List<String> arguments = arguments();
        final String name = arguments.get(arguments.indexOf("--end--") - 1);
        assertThat(arguments).containsSubsequence("--end--", "network", "rm", name);

        fail(125, "Error: planted");
        assertThatThrownBy(() -> engine.createNetwork(TASK))
                .isInstanceOf(EngineException.class)
                .hasMessageMatching(
                        "(?s).*planted.*the network beside-\\S+ may be left.*planted.*");
    }

    @Test
    void theRuleIsLoadedThroughAPipeAndReadBack() throws Exception {
        engine.guard(NETWORK);

        assertThat(noted("rules")).isEqualTo(NetworkRule.put(NETWORK));
        assertThat(arguments())
                .containsExactly(
                        "unshare",
                        "--rootless-netns",
                        "/usr/sbin/nft",
                        "-f",
                        "-",
                        "--end--",
                        "unshare",
                        "--rootless-netns",
                        "/usr/sbin/nft",
                        "--json",
                        "list",
                        "table",
                        "inet",
                        NETWORK.bridge(),
                        "--end--");
    }

    // Harm: nft that loaded nothing and ended well passes for a rule.
    @Test
    void aRuleThatIsNotListedAsItWasPutOrDoesNotLoadIsNone() throws Exception {
        Files.writeString(directory.resolve("listed"), "{\"nftables\":[]}");
        assertThatThrownBy(() -> engine.guard(NETWORK))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("does not stand");

        Files.writeString(directory.resolve("listed"), NetworkRuleTest.LISTED);
        Files.writeString(directory.resolve("loads"), "1");
        assertThatThrownBy(() -> engine.guard(NETWORK)).isInstanceOf(EngineException.class);
    }

    @Test
    void aNetworkGoesByItsNameAfterItsRuleAndOneInUseStays() throws Exception {
        engine.removeNetwork(NETWORK);
        assertThat(noted("rules")).isEqualTo(NetworkRule.taken(NETWORK.bridge()));
        assertThat(arguments())
                .as("podman takes one in use away when it is named by its id")
                .containsSubsequence("unshare", "network", "rm", NETWORK.name())
                .doesNotContain(NETWORK.id(), "--force", "-f=true");

        fail(1, "Error: unable to find network with name or ID x: network not found");
        engine.removeNetwork(NETWORK);
        fail(2, "Error: \"x\" has associated containers with it: network is being used");
        assertThatThrownBy(() -> engine.removeNetwork(NETWORK)).isInstanceOf(EngineException.class);
    }

    // Harm: a network stays for ever, since podman fails when its shared namespace goes.
    @Test
    void aRuleThatWentWithItsNamespaceIsGone() throws Exception {
        Files.writeString(directory.resolve("loads"), "126");
        Files.writeString(
                directory.resolve("tables"), "{\"nftables\":[{\"metainfo\":{\"version\":\"1\"}}]}");

        engine.removeNetwork(NETWORK);

        assertThat(arguments()).containsSubsequence("list", "tables", "network", "rm");
    }

    // Harm: an error of nft itself passes for a rule that is gone.
    @Test
    void aRuleThatIsStillThereOrCannotBeAskedForKeepsItsNetwork() throws Exception {
        Files.writeString(directory.resolve("loads"), "126");
        for (final String tables : List.of(NetworkRuleTest.LISTED, "")) {
            Files.writeString(directory.resolve("tables"), tables);

            assertThatThrownBy(() -> engine.removeNetwork(NETWORK))
                    .isInstanceOf(EngineException.class);
        }

        assertThat(arguments()).doesNotContain("rm");
    }

    // Harm: a container that is gone is reported as one that could not be removed.
    @Test
    void whatPodmanDidBeforeItFailedAtTheNetworkCounts() throws Exception {
        for (final String verb : List.of("rm", "stop")) {
            Files.writeString(directory.resolve("code-" + verb), "125");
        }
        answer(SEEN.formatted("exited", false));
        engine.stop(ID, Duration.ZERO);
        assertThatThrownBy(() -> engine.remove(ID))
                .as("it is there")
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("planted");

        answer(SEEN.formatted("running", true));
        assertThatThrownBy(() -> engine.stop(ID, Duration.ZERO))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("planted");

        fail(125, "Error: no such container");
        engine.remove(ID);
        assertThatThrownBy(() -> engine.stop(ID, Duration.ZERO))
                .isInstanceOf(EngineException.class);
    }

    private static final String SEEN =
            "{\"State\":{\"Status\":\"%s\",\"Running\":%s,\"ExitCode\":0},\"Created\":\"x\"}";

    @Test
    void theAddressIsReadFromTheHoldersOwnNetwork() throws Exception {
        answer("{\"" + NETWORK.name() + "\":{\"IPAddress\":\"10.89.0.2\"}}");
        assertThat(engine.address(HOLDER, NETWORK)).isEqualTo("10.89.0.2");

        answer("{\"" + NETWORK.name() + "\":{\"IPAddress\":\"\"}}");
        assertThatThrownBy(() -> engine.address(HOLDER, NETWORK))
                .isInstanceOf(EngineException.class);
    }

    private static String network(final String task) {
        return "{\"name\":\""
                + NETWORK.name()
                + "\",\"id\":\""
                + NETWORK.id()
                + "\",\"network_interface\":\""
                + NETWORK.bridge()
                + "\",\"subnets\":[{\"gateway\":\"10.89.0.1\"}],\"labels\":{\""
                + PodmanEngine.LABEL
                + "\":\""
                + task
                + "\"}}";
    }

    @Test
    void onlyTheTasksOwnNetworksAreFound() throws Exception {
        answer(
                "["
                        + network(TASK)
                        + ","
                        + network(TestServer.OTHER_TASK)
                        + ",{\"name\":\"podman\"}]");

        assertThat(engine.networks(TASK)).containsExactly(NETWORK);
    }

    // Harm: gVisor makes no control group, so a container runs without the task's bounds.
    @Test
    void underGvisorNothingStartsWhereNoSliceCanHoldIt() {
        assertThatThrownBy(() -> engine.prepare(ID, "porelo-task.slice"))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("bounds");
        assertThatThrownBy(() -> engine.start(ID, "porelo-task.slice"))
                .isInstanceOf(EngineException.class);

        assertThat(directory.resolve("arguments")).doesNotExist();
    }

    // Harm: a client that ends its side first loses the end of its answer.
    @Test
    void aWayEndsItsInputAloneAndGivesWhatTheProgramStillSends() throws Exception {
        answer("");
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            way.input().write("query ".getBytes(StandardCharsets.US_ASCII));
            way.input().flush();
            assertThat(way.output().readNBytes(6)).as("before the end").hasSize(6);

            way.endInput();

            assertThat(new String(way.output().readAllBytes(), StandardCharsets.US_ASCII))
                    .isEqualTo("last");
        }
        assertThat(arguments())
                .containsExactly(
                        "exec",
                        "--interactive",
                        "--env=LD_PRELOAD=",
                        "--env=LD_AUDIT=",
                        "--env=LD_LIBRARY_PATH=",
                        ID,
                        "/.porelo/ld-linux.so.2",
                        "--library-path",
                        "/.porelo",
                        "/.porelo/socat",
                        "-d",
                        "-d",
                        "-t",
                        "86400",
                        "-",
                        "TCP4:127.0.0.1:5432",
                        "--end--");
        assertThat(noted("environment")).doesNotContain("CONTAINERS_CONF");
        assertThatThrownBy(() -> engine.connect(ID, 0, TestServer.NO_CARRIER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // Harm: a client that reads an answer to its end waits for ever, since the port's end stays
    // unseen while the client's own side is open.
    @Test
    @Timeout(30)
    void aWayEndsOnceThePortHasEndedItsSide() throws Exception {
        answer("");
        Files.writeString(
                directory.resolve("notice"),
                "2026/12/26 10:27:29 socat[5] N socket 2 (fd 5) is at EOF\n");
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            assertThat(new String(way.output().readAllBytes(), StandardCharsets.US_ASCII))
                    .isEqualTo("wholelast");
        }
    }

    // Harm: the client's own end, or another notice, cuts what the client still sends.
    @Test
    @Timeout(30)
    void noOtherNoticeEndsTheInput() throws Exception {
        answer("");
        Files.writeString(
                directory.resolve("notice"),
                """
                2026/12/26 10:27:29 socat[5] N starting data transfer loop with FDs [0,1] and [5,5]
                2026/12/26 10:27:29 socat[5] N socket 1 (fd 0) is at EOF
                """);
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            assertThat(way.output().readNBytes(5)).hasSize(5);
            Thread.sleep(300);

            way.input().write("query".getBytes(StandardCharsets.US_ASCII));
            way.input().flush();

            assertThat(way.output().readNBytes(5)).as("what the client sent after it").hasSize(5);
        }
    }

    // Harm: a build's variable steers the program that runs on this host.
    @Test
    void theBuildsVariablesNeverReachPodmansOwnEnvironment() throws Exception {
        final Map<String, String> variables =
                Map.of(
                        "LD_PRELOAD", "/evil.so",
                        "PATH", "/evil",
                        "CONTAINERS_CONF", "/evil.conf",
                        "PASSWORD", "hunter2 #\"'\\ ");

        engine.create(creation(List.of(), variables, false, null));

        assertThat(noted("environment"))
                .contains("HOME=/home/person", "PATH=/usr/bin:/bin")
                .doesNotContain("evil", "LD_PRELOAD", "CONTAINERS_CONF", "hunter2", "PROXY");
        assertThat(noted("arguments")).doesNotContain("hunter2", "evil", "LD_PRELOAD");
        assertThat(noted("variables").lines().toList())
                .containsExactly(
                        "CONTAINERS_CONF=/evil.conf",
                        "LD_PRELOAD=/evil.so",
                        "PASSWORD=hunter2 #\"'\\ ",
                        "PATH=/evil");
    }

    // Harm: a server that is killed while podman makes a container leaves its password in a file.
    @Test
    void noFileHoldsTheVariablesWhileAContainerIsMadeOrAfterwards() throws Exception {
        final Engine.Creation creation = creation(List.of(), Map.of("A", "hunter2"), false, null);
        engine.create(creation);
        assertThat(noted("variables")).as("what podman read").isEqualTo("A=hunter2\n");
        assertThat(noted("during")).as("the engine's folder at that time").isEmpty();
        assertThat(folder).isEmptyDirectory();

        fail(125, "Error: no space under /home/person/.local/share\n");
        assertThatThrownBy(() -> engine.create(creation))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("no space")
                .hasMessageNotContaining("hunter2")
                .hasMessageNotContaining("/home/person");
        assertThat(folder).isEmptyDirectory();
    }

    // Harm: podman repeats a password in its error, and the build's output and a log keep it.
    @Test
    void podmansErrorIsHandedOnWithoutTheValuesItWasGiven() throws Exception {
        final Map<String, String> variables =
                Map.of("SHORT", "marker", "LONG", "marker-long", "ODD", "a \"b\"\\c");
        fail(125, "Error: 'marker-long' and 'marker' and \"a \\\"b\\\"\\\\c\" on the disk\n");

        assertThatThrownBy(() -> engine.create(creation(List.of(), variables, false, null)))
                .isInstanceOf(EngineException.class)
                .hasMessage("podman create failed: Error: '***' and '***' and \"***\" on the disk");

        fail(125, "Error: no room for one-marker\ntwo-marker, nor for \"one-marker\" alone\n");
        assertThatThrownBy(
                        () ->
                                engine.createSecret(
                                        TASK,
                                        "one-marker\ntwo-marker".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("no room for")
                .hasMessageNotContaining("marker");

        fail(125, "Error: \"one\\btwo\" is not taken\n");
        assertThatThrownBy(
                        () ->
                                engine.create(
                                        creation(
                                                List.of(),
                                                Map.of("BELL", "one\btwo"),
                                                false,
                                                null)))
                .as("a character podman writes in a form of its own")
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("left out")
                .hasMessageNotContaining("one")
                .hasMessageNotContaining("two");
    }

    // Harm: a value of the image is cut, or printed where the image is named.
    @Test
    void anImagesVariablesAreReadWholeAndNeverPrinted() throws Exception {
        answer("{\"Env\":[\"PATH=/usr/bin\",\"OPTIONS=-Da=hunter2 -Db\",\"EMPTY=\",\"BARE\"]}\n");

        final Engine.Image image = engine.image(ID);

        assertThat(image.variables())
                .isEqualTo(
                        Map.of(
                                "PATH", "/usr/bin",
                                "OPTIONS", "-Da=hunter2 -Db",
                                "EMPTY", "",
                                "BARE", ""));
        assertThat(image.toString()).contains("OPTIONS").doesNotContain("hunter2");
    }

    @Test
    void aSecretIsHandedOverOnStandardInputAlone() throws Exception {
        final String name =
                engine.createSecret(TASK, "hunter2\nhunter3".getBytes(StandardCharsets.UTF_8));

        assertThat(noted("input")).isEqualTo("hunter2\nhunter3");
        assertThat(noted("arguments") + noted("environment")).doesNotContain("hunter");
        assertThat(arguments())
                .containsExactly(
                        "secret",
                        "create",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        name,
                        "-",
                        "--end--");
    }

    // Harm: what podman does not say is taken for "there is none".
    @Test
    void aContainerThatIsNotThereIsToldFromOneThatCannotBeRead() throws Exception {
        answer(
                "{\"State\":{\"Status\":\"exited\",\"Running\":false,\"ExitCode\":7,"
                        + "\"OOMKilled\":true,\"StartedAt\":\"a\",\"FinishedAt\":\"b\"},"
                        + "\"Created\":\"c\"}\n");
        assertThat(engine.inspect(ID))
                .contains(new Engine.Seen("exited", false, 7, true, "c", "a", "b"));

        fail(125, "Error: no such container " + ID);
        assertThat(engine.inspect(ID)).isEmpty();

        fail(125, "Error: database is locked");
        assertThatThrownBy(() -> engine.inspect(ID)).isInstanceOf(EngineException.class);
    }

    private static String listed(final String id, final String task) {
        return "{\"Id\":\""
                + id
                + "\",\"Labels\":{\""
                + PodmanEngine.LABEL
                + "\":\""
                + task
                + "\"}}";
    }

    // Harm: the person's container goes, since podman's filter took it for the task's.
    @Test
    void onlyWhatNamesTheTaskInItsWholeLabelIsFound() throws Exception {
        answer(
                "["
                        + listed(ID, TASK)
                        + ","
                        + listed(HOLDER, TestServer.OTHER_TASK)
                        + ",{\"Id\":\""
                        + "7".repeat(64)
                        + "\",\"Labels\":null}]");

        assertThat(engine.labelled(TASK)).containsExactly(new Engine.Labelled(ID, false));
        answer(
                "["
                        + listed(ID, TASK)
                                .replace("\"}}", "\",\"" + PodmanEngine.HOLDER + "\":\"yes\"}}")
                        + "]");
        assertThat(engine.labelled(TASK)).containsExactly(new Engine.Labelled(ID, true));
        assertThatThrownBy(() -> engine.labelled("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anythingButAFullIdNeverBecomesAnArgument() {
        for (final String other : List.of("", "--all", "name", ID.substring(1))) {
            assertThatThrownBy(() -> engine.remove(other))
                    .as(other)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(directory.resolve("arguments")).doesNotExist();
    }

    @Test
    void aStopAndARemovalNameTheirTimes() throws Exception {
        engine.stop(ID, Duration.ofSeconds(10));
        engine.remove(ID);

        assertThat(arguments()).contains("--time=10", "--force", "--time=2");
    }

    @Test
    void aCopysProgramRunsAsRootWithNoOtherRightAndIsSentBytes() throws Exception {
        // Harm: a program that follows the build's paths has more rights than the container.
        try (Transfer program = engine.transfer(ID, List.of("/.porelo/ld", "--privileged"))) {
            program.input().write("marker".getBytes());
            program.endInput();
            assertThat(program.exitCode()).isZero();
        }

        assertThat(arguments())
                .containsExactly(
                        "exec",
                        "--interactive",
                        "--user=0",
                        "--env=LD_PRELOAD=",
                        "--env=LD_AUDIT=",
                        "--env=LD_LIBRARY_PATH=",
                        "--env=TAR_OPTIONS=",
                        ID,
                        "/.porelo/ld",
                        "--privileged",
                        "--end--");
    }

    @Test
    void aCommandOfPorelosOwnGivesItsCode() throws Exception {
        fail(127, "");

        assertThat(engine.run(ID, List.of("/.porelo/ld"))).isEqualTo(127);
        assertThat(arguments())
                .as("no library of the image's is loaded into it")
                .containsExactly(
                        "exec",
                        "--env=LD_PRELOAD=",
                        "--env=LD_AUDIT=",
                        "--env=LD_LIBRARY_PATH=",
                        ID,
                        "/.porelo/ld",
                        "--end--");
    }

    @Test
    void aCommandInAContainerHasNoInputAndPorelosEnvironment() throws Exception {
        answer("hello\n");
        fail(3, "warned\n");
        try (Engine.Running running = engine.exec(ID, List.of("--user=0", "x"))) {
            assertThat(new String(running.output().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("hello\n");
            assertThat(new String(running.errors().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("warned\n");
            assertThat(running.exitCode()).isEqualTo(3);
        }
        assertThat(arguments()).containsExactly("exec", ID, "--user=0", "x", "--end--");
        assertThat(noted("environment")).doesNotContain("CONTAINERS_CONF");
    }
}
