package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tests that nothing of a task stays, and nothing of another goes. */
class ContainerCleanupTest {

    private final FakeEngine engine = new FakeEngine();

    private final ContainerCleanup cleanup = new ContainerCleanup(engine);

    @Test
    void whatCarriesTheTasksIdGoesWithoutAnyRecord() {
        // As a server killed between podman's create and the record leaves it.
        engine.foreign(TestServer.TASK);
        engine.createSecret(TestServer.TASK, "x".getBytes(StandardCharsets.US_ASCII));
        final String other = engine.foreign(TestServer.OTHER_TASK);
        final String kept =
                engine.createSecret(TestServer.OTHER_TASK, "y".getBytes(StandardCharsets.US_ASCII));

        assertThat(cleanup.clean(TestServer.TASK).nothing()).isTrue();

        assertThat(engine.containers).containsOnlyKeys(other);
        assertThat(engine.secrets).containsOnlyKeys(kept);
    }

    // Harm: a sleeping container stays on this host for each server that was killed.
    @Test
    void aHolderWithoutItsContainerGoesToo() {
        engine.createHolder(TestServer.TASK, TestServer.TASK_IMAGE, null, null);

        assertThat(cleanup.clean(TestServer.TASK).nothing()).isTrue();

        assertThat(engine.containers).isEmpty();
    }

    // Harm: a person is told that something is left, and not what.
    @Test
    void whatIsLeftIsSaidByItsKindsAndThenWhy() {
        assertThat(
                        new ContainerCleanup.Left(
                                        List.of("c1", "c2"),
                                        List.of("s"),
                                        List.of("n"),
                                        List.of("why"))
                                .said())
                .isEqualTo("containers c1 c2, secrets s, networks n; why");
        assertThat(new ContainerCleanup.Left(List.of(), List.of(), List.of("n"), List.of()).said())
                .isEqualTo("networks n");
    }

    // Podman lets no container go that another's network depends on.
    @Test
    void aHolderGoesAfterItsContainerInWhateverOrderTheyAreFound() {
        for (int i = 0; i < 8; i++) {
            final String holder =
                    engine.createHolder(TestServer.TASK, TestServer.TASK_IMAGE, null, null);
            engine.create(
                    new Engine.Creation(
                            TestServer.TASK,
                            TestServer.POSTGRES,
                            null,
                            List.of("x"),
                            null,
                            null,
                            Map.of(),
                            Map.of(),
                            null,
                            true,
                            holder,
                            TestServer.NO_CARRIER,
                            null));
        }

        final List<String> holders = engine.holders();

        assertThat(cleanup.clean(TestServer.TASK).nothing()).isTrue();

        assertThat(engine.containers).isEmpty();
        final List<String> removals =
                engine.asked.stream().filter(each -> each.startsWith("remove ")).toList();
        assertThat(removals).as("each asked for once").hasSize(16);
        assertThat(removals.subList(8, 16))
                .containsExactlyInAnyOrderElementsOf(
                        holders.stream().map(each -> "remove " + each).toList());
    }

    // Harm: a network's rule goes while a container still runs in it, which then reaches this host.
    @Test
    void aNetworkGoesOnlyOnceNoContainerIsLeft() {
        final Engine.Network network = engine.createNetwork(TestServer.TASK);
        final Engine.Network other = engine.createNetwork(TestServer.OTHER_TASK);
        final String holder =
                engine.createHolder(
                        TestServer.TASK,
                        TestServer.TASK_IMAGE,
                        null,
                        new Engine.Place(network, List.of("db")));
        engine.failing.add("remove");

        final ContainerCleanup.Left left = cleanup.clean(TestServer.TASK);

        assertThat(left.containers()).containsExactly(holder);
        assertThat(left.networks()).containsExactly(network.name());
        assertThat(left.reasons().toString()).contains(network.name());
        assertThat(engine.asked).doesNotContain("unnetwork " + network.id());

        engine.failing.clear();
        assertThat(cleanup.clean(TestServer.TASK).nothing()).isTrue();
        assertThat(engine.networks).as("another task's stays").containsOnlyKeys(other.id());
    }

    @Test
    void aNetworkThatStaysIsNamedAndTriedAgain() {
        final Engine.Network network = engine.createNetwork(TestServer.TASK);
        engine.failing.add("unnetwork");

        final ContainerCleanup.Left left = cleanup.clean(TestServer.TASK);

        assertThat(left.nothing()).isFalse();
        assertThat(left.networks()).containsExactly(network.name());
        assertThat(left.reasons())
                .containsExactly(
                        "the network "
                                + network.name()
                                + " is left: podman unnetwork failed: planted");
        engine.failing.clear();
        assertThat(cleanup.clean(TestServer.TASK).nothing()).isTrue();
    }

    // Harm: a removal podman refused is reported as done.
    @Test
    void whatStaysIsNamedWithPodmansReason() {
        final String id = engine.foreign(TestServer.TASK);
        engine.failing.add("remove");

        final ContainerCleanup.Left left = cleanup.clean(TestServer.TASK);

        assertThat(left.nothing()).isFalse();
        assertThat(left.containers()).containsExactly(id);
        assertThat(left.reasons()).containsExactly("podman remove failed: planted");
    }

    @Test
    void aListThatCannotBeReadIsNoEmptyOne() {
        engine.failing.add("list");

        assertThatThrownBy(() -> cleanup.clean(TestServer.TASK))
                .isInstanceOf(EngineException.class);
    }
}
