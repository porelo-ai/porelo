package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/** Tests for {@link PodmanArguments}, covering the flags that are not negotiable. */
class PodmanArgumentsTest {

    @Test
    void mountsAFileReadOnlyAndRelabelsItForThisContainerAlone() {
        final var file = java.nio.file.Path.of("/state/task/authority.pem");
        final var specification =
                new ContainerDescription("box", "ubuntu:24.04")
                        .volumeReadOnly(
                                file,
                                "/porelo/host-ca.pem",
                                ContainerDescription.Volume.Purpose.HAND_IN);

        assertThat(PodmanArguments.create(specification))
                .as("a task must neither change its authority nor take another task's label")
                .containsSequence("--volume", file + ":/porelo/host-ca.pem:ro,Z");
    }

    private List<String> arguments() {
        return PodmanArguments.create(
                new ContainerDescription("box", "ubuntu:24.04").command("sleep", "infinity"));
    }

    @Test
    void boundsCpuAndWorkerPoolsByDefault() {
        final ContainerDescription specification = new ContainerDescription("box", "ubuntu:24.04");
        assertThat(PodmanArguments.create(specification))
                .as("a large host must not grow a task's worker pools past its memory and pids")
                .containsSequence("--cpus", "4")
                .containsSequence("--env-merge", "OMP_NUM_THREADS=${OMP_NUM_THREADS:-4}");
    }

    @Test
    void leavesCpuAndWorkerPoolsAloneWhenTheProjectOptsOut() {
        final ContainerDescription specification =
                new ContainerDescription("box", "ubuntu:24.04")
                        .limits(
                                new Limits(
                                        Limits.DEFAULT_MEMORY,
                                        null,
                                        Limits.DEFAULT_PIDS,
                                        Limits.DEFAULT_HAND_IN));
        assertThat(PodmanArguments.create(specification))
                .as("opting out must remove both the quota and the worker hint")
                .doesNotContain("--cpus", "--env-merge", "OMP_NUM_THREADS");
        assertThat(specification.environment())
                .as("no hidden worker hint")
                .doesNotContainKey("OMP_NUM_THREADS");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"2.5, 2", "0.5, 1"})
    void roundsWorkerPoolsDownButAlwaysLeavesOneThread(String cpus, String threads) {
        final ContainerDescription specification =
                new ContainerDescription("box", "ubuntu:24.04")
                        .limits(new Limits("8g", cpus, 2048, Limits.DEFAULT_HAND_IN));
        assertThat(PodmanArguments.create(specification))
                .as("fractional quotas must not round worker pools up or leave zero workers")
                .containsSequence("--cpus", cpus)
                .containsSequence(
                        "--env-merge", "OMP_NUM_THREADS=${OMP_NUM_THREADS:-" + threads + "}");
    }

    @Test
    void keepsTheImagesThreadSettingAsTheDefault() {
        assertThat(arguments())
                .as("Podman must keep the image's nonempty setting instead of overwriting it")
                .containsSequence("--env-merge", "OMP_NUM_THREADS=${OMP_NUM_THREADS:-4}")
                .doesNotContain("OMP_NUM_THREADS=4", "OMP_NUM_THREADS");
    }

    @Test
    void keepsTheProjectsThreadSettingRegardlessOfSetterOrder() {
        for (boolean environmentFirst : List.of(true, false)) {
            final ContainerDescription specification =
                    new ContainerDescription("box", "ubuntu:24.04");
            if (environmentFirst) {
                specification.environment("OMP_NUM_THREADS", "7");
            }
            specification.limits(new Limits("8g", "2.5", 2048, Limits.DEFAULT_HAND_IN));
            if (!environmentFirst) {
                specification.environment("OMP_NUM_THREADS", "7");
            }
            assertThat(PodmanArguments.create(specification))
                    .as("the project's explicit hint wins")
                    .containsSequence("--env", "OMP_NUM_THREADS")
                    .doesNotContain("--env-merge");
            assertThat(specification.environment())
                    .as("names and values come from the same spec")
                    .containsEntry("OMP_NUM_THREADS", "7");
        }
    }

    @Test
    void givesEveryGuaranteePodmanClaimsWithAnArgumentOfItsOwn() {

        // What podman's facts claim for a task is what these arguments do: a guarantee claimed with
        // no argument here behind it, or one added to the enum without one, fails this test.
        final Map<Guarantee, Predicate<List<String>>> given = new EnumMap<>(Guarantee.class);
        // A container that is not removed when it stops keeps its filesystem until it is.
        given.put(
                Guarantee.KEEPS_WORK_OVER_STOP,
                arguments -> arguments.stream().noneMatch(argument -> argument.startsWith("--rm")));
        given.put(
                Guarantee.NO_NEW_PRIVILEGES,
                arguments ->
                        java.util.Collections.indexOfSubList(
                                        arguments, List.of("--security-opt", "no-new-privileges"))
                                >= 0);
        given.put(
                Guarantee.CAPABILITIES_DROPPED,
                arguments ->
                        java.util.Collections.indexOfSubList(
                                        arguments, List.of("--cap-drop", "ALL"))
                                >= 0);
        given.put(
                Guarantee.PRIVATE_NETWORK,
                arguments ->
                        java.util.Collections.indexOfSubList(
                                        arguments, List.of("--network", "private"))
                                >= 0);
        given.put(Guarantee.REAPING_INIT, arguments -> arguments.contains("--init"));
        given.put(
                Guarantee.MEMORY_LIMIT,
                arguments ->
                        java.util.Collections.indexOfSubList(arguments, List.of("--memory", "3g"))
                                >= 0);
        given.put(
                Guarantee.PROCESSOR_LIMIT,
                arguments ->
                        java.util.Collections.indexOfSubList(arguments, List.of("--cpus", "1.5"))
                                >= 0);
        given.put(
                Guarantee.PROCESS_LIMIT,
                arguments ->
                        java.util.Collections.indexOfSubList(
                                        arguments, List.of("--pids-limit", "321"))
                                >= 0);
        final List<String> arguments =
                PodmanArguments.create(
                        new ContainerDescription("box", "ubuntu:24.04")
                                .limits(new Limits("3g", "1.5", 321, Limits.DEFAULT_HAND_IN))
                                .command("sleep", "infinity"));

        assertThat(new Podman(new FakeCommandRunner()).facts().guarantees())
                .as("podman claims every guarantee")
                .containsExactlyInAnyOrder(Guarantee.values());
        assertThat(given.keySet())
                .as("every guarantee has the argument that gives it")
                .isEqualTo(EnumSet.allOf(Guarantee.class));
        given.forEach(
                (guarantee, argument) ->
                        assertThat(argument.test(arguments))
                                .as("%s is given by %s", guarantee, arguments)
                                .isTrue());
    }

    @Test
    void handsNoProxyVariableOfTheAccountIntoATask() {

        // podman copies http_proxy and its kin from its own environment by default: a task's tools
        // would then ask a proxy its firewall drops, and a user name in one would be the agent's.
        assertThat(arguments())
                .as("an argument of podman's own, before the image")
                .contains("--http-proxy=false")
                .satisfies(
                        made ->
                                assertThat(made.indexOf("--http-proxy=false"))
                                        .isLessThan(made.indexOf("ubuntu:24.04")));
    }

    @Test
    void alwaysDropsPrivileges() {
        assertThat(arguments())
                .containsSequence("--security-opt", "no-new-privileges")
                .containsSequence("--cap-drop", "ALL");
    }

    @Test
    void addsBackExactlyTheThreeCapabilitiesPorelosOwnRootNeeds() {

        // Porelo's tmux server runs as the container's root and drops each pane to the agent with
        // setpriv, which needs the first two; its forwarder binds the task's ports 53, 80 and 443
        // with the third. Nothing else is added back.
        final List<String> arguments = arguments();
        final List<String> added = new java.util.ArrayList<>();
        for (int i = 0; i < arguments.size() - 1; i++) {
            if (arguments.get(i).equals("--cap-add")) {
                added.add(arguments.get(i + 1));
            }
        }
        assertThat(added).containsExactly("SETUID,SETGID,NET_BIND_SERVICE");
        assertThat(arguments).noneMatch(argument -> argument.startsWith("--cap-add="));
    }

    @Test
    void createsTheContainerAsRootSoTheAgentsExecsHoldNoCapability() {

        // Measured with podman 5.7: a container whose user is not root gets every added capability
        // in its ambient set, in every exec, and the agent could setuid(0). Created as root, an
        // exec with '--user agent' holds none.
        assertThat(arguments()).containsSequence("--user", "root");
    }

    @Test
    void namesAVariableOnTheCommandLineAndCarriesItsValueElsewhere() {

        // An argument list is world-readable - /proc/<pid>/cmdline is mode 444 and neither
        // supported distribution mounts /proc with hidepid, measured - and an environment is not.
        // Podman copies the value from its own environment when it is given only the name.
        final ContainerDescription specification =
                new ContainerDescription("box", "ubuntu:24.04")
                        .environment("PORELO_TOKEN", "porelo_pt_a_secret_value");

        assertThat(PodmanArguments.create(specification)).containsSequence("--env", "PORELO_TOKEN");
        assertThat(PodmanArguments.create(specification))
                .noneMatch(argument -> argument.contains("porelo_pt_a_secret_value"));
        assertThat(specification.environment())
                .containsEntry("PORELO_TOKEN", "porelo_pt_a_secret_value");
    }

    @Test
    void neverPutsAValueBesideAVariableName() {

        // The rule rather than one instance of it: no --env argument may carry a value, whatever is
        // added here later.
        final List<String> arguments =
                PodmanArguments.create(
                        new ContainerDescription("box", "ubuntu:24.04")
                                .environment("ONE", "first")
                                .environment("TWO", "second"));

        for (int i = 0; i < arguments.size() - 1; i++) {
            if ("--env".equals(arguments.get(i))) {
                assertThat(arguments.get(i + 1)).doesNotContain("=");
            }
        }
        assertThat(arguments).contains("--env");
    }

    @Test
    void alwaysAddsAnInitProcess() {

        // PID 1 is 'sleep infinity', which never calls wait(), so an orphan becomes a zombie
        // holding a PID for the life of the container.
        assertThat(arguments()).contains("--init");
    }

    // Harm: with every process of the person alike, the kernel may end porelod for a full task.
    @Test
    void everythingInATaskGoesBeforePorelodWhenMemoryIsOut() {
        assertThat(arguments()).containsOnlyOnce("--oom-score-adj=300");
    }

    @Test
    void limitsMemoryAndProcessesWithoutBeingAsked() {
        assertThat(arguments())
                .containsSequence("--memory", Limits.DEFAULT_MEMORY)
                .containsSequence("--pids-limit", String.valueOf(Limits.DEFAULT_PIDS));
    }

    @Test
    void passesNoMemoryFlagWhenTheProjectOptedOut() {

        // The negative case: an empty value would be passed to podman as a limit of nothing.
        final List<String> arguments =
                PodmanArguments.create(
                        new ContainerDescription("box", "ubuntu:24.04")
                                .limits(new Limits(null, null, 4096, Limits.DEFAULT_HAND_IN)));

        assertThat(arguments).doesNotContain("--memory");
        assertThat(arguments).containsSequence("--pids-limit", "4096");
    }

    @Test
    void carriesTheProjectsOwnLimits() {
        assertThat(
                        PodmanArguments.create(
                                new ContainerDescription("box", "ubuntu:24.04")
                                        .limits(
                                                new Limits(
                                                        "2g", "1.5", 512, Limits.DEFAULT_HAND_IN))))
                .containsSequence("--memory", "2g")
                .containsSequence("--cpus", "1.5")
                .containsSequence("--pids-limit", "512");
    }

    @Test
    void givesATaskWithItsOwnResolverNoSearchDomainOfTheHost() {

        // The host's search line was copied into the task: it learned internal domain names, and a
        // refused name was asked once per domain.
        assertThat(
                        PodmanArguments.create(
                                new ContainerDescription("box", "ubuntu:24.04")
                                        .resolver("10.88.0.53")))
                .containsSequence("--dns", "10.88.0.53")
                .contains("--dns-search=.");
        assertThat(arguments())
                .as("no resolver of its own, nothing about DNS")
                .doesNotContain("--dns-search=.");
    }
}
