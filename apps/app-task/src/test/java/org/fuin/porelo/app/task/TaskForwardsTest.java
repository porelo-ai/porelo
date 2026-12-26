package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** The task's ports that stand for its containers' ports. */
class TaskForwardsTest {

    private static final String TASK = "b".repeat(64);

    private static final String ID = "a".repeat(64);

    private final List<String> asked = java.util.Collections.synchronizedList(new ArrayList<>());

    private final Deque<Integer> exits = new ArrayDeque<>();

    private final AtomicInteger next = new AtomicInteger(40000);

    /** Never opened: each call takes its whole time where it is set. */
    private volatile CountDownLatch slow;

    private final AtomicInteger inside = new AtomicInteger();

    private final AtomicInteger together = new AtomicInteger();

    private final TaskForwards forwards = forwards(null);

    private TaskForwards forwards(final RuntimeException failure) {
        final TaskCommands commands =
                (TaskCommands)
                        Proxy.newProxyInstance(
                                TaskCommands.class.getClassLoader(),
                                new Class<?>[] {TaskCommands.class},
                                (proxy, method, given) -> {
                                    assertThat(method.getName()).isEqualTo("askAsRoot");
                                    if (failure != null) {
                                        throw failure;
                                    }
                                    assertThat(given[0]).isEqualTo(TASK);
                                    if (slow != null) {
                                        together.accumulateAndGet(
                                                inside.incrementAndGet(), Math::max);
                                        slow.await(200, TimeUnit.MILLISECONDS);
                                        inside.decrementAndGet();
                                    }
                                    asked.add(
                                            String.join(
                                                    " ",
                                                    ((List<?>) given[1])
                                                            .stream()
                                                                    .map(String::valueOf)
                                                                    .toList()));
                                    final Integer exit = exits.poll();
                                    return new CommandResult(
                                            Command.of("podman"),
                                            exit == null ? 0 : exit,
                                            "",
                                            "said");
                                });
        return new TaskForwards(TASK, 50, commands, LimitFactors.DEFAULT, next::getAndIncrement);
    }

    @Test
    void aPortTheBuildAsksForIsOpenedOrRefusedAsTaken() throws IOException {
        assertThat(forwards.open(ID, 5432, 15432)).isEqualTo(15432);

        exits.add(TaskForwards.TAKEN);
        assertThatThrownBy(() -> forwards.open(ID, 5432, 15432))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("15432 is taken");
    }

    @Test
    void twoContainersNeverOpenAPortAtOnce() throws Exception {
        // Harm: both see the one listener that came up, and a build's connection to one container
        // ends in the other.
        slow = new CountDownLatch(1);
        final Thread other =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        forwards.open("c".repeat(64), 5432, 15432);
                                    } catch (final IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        forwards.open(ID, 5432, 15432);
        other.join();

        assertThat(asked).hasSize(2);
        assertThat(together).hasValue(1);
    }

    @Test
    void aFreePortIsLookedForPastThoseThatAreTaken() throws IOException {
        exits.addAll(List.of(TaskForwards.TAKEN, TaskForwards.TAKEN, 0));

        assertThat(forwards.open(ID, 5432, 0)).isEqualTo(40002);
        assertThat(asked).hasSize(3);
    }

    @Test
    void aTaskWithoutAFreePortIsToldAfterABoundedNumberOfTries() {
        // Harm: a build that takes every port keeps the server asking for ever.
        for (int i = 0; i < 100; i++) {
            exits.add(TaskForwards.TAKEN);
        }

        assertThatThrownBy(() -> forwards.open(ID, 5432, 0)).hasMessageContaining("no free port");
        assertThat(asked).hasSize(20);
    }

    @Test
    void anotherFailureIsNotTakenForATakenPort() {
        exits.add(127);

        assertThatThrownBy(() -> forwards.open(ID, 5432, 0)).hasMessageContaining("exit 127");
        assertThat(asked).hasSize(1);
    }

    // Harm: a killed server's ports stay taken in the task, or the build's own calls end too.
    @Test
    void theEndOfAllMeansEveryContainersListenerAndNotTheCallsOwn() throws Exception {
        forwards.endAll();

        final String script = asked.getLast();
        assertThat(ends(script, ContainerWay.listener(40000, ID, 8000, 50, LimitFactors.DEFAULT)))
                .as("a container's listener")
                .isTrue();
        assertThat(
                        ends(
                                script,
                                ContainerWay.listener(
                                        2375, ContainerWay.CALLS, 2375, 50, LimitFactors.DEFAULT)))
                .as("the listener for the build's calls")
                .isFalse();
        assertThatThrownBy(() -> forwards(new ContainerException("gone")).endAll())
                .as("a task that could not be asked is asked again")
                .isInstanceOf(IOException.class);
    }

    /** Whether the script's pattern takes a listener's command line, told by a real shell. */
    private static boolean ends(final String script, final String listener) throws Exception {
        final String pattern = script.replaceAll("(?s).*\\)\" in (.*?)\\) kill .*", "$1");
        final String line =
                listener.substring(listener.lastIndexOf("/usr/bin/socat")).replace("'", "");
        final Process shell =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "case \"$1\" in " + pattern + ") exit 0;; esac; exit 1",
                                "sh",
                                line)
                        .start();
        return shell.waitFor() == 0;
    }

    @Test
    void theEndNamesTheOneContainerAndSurvivesATaskThatIsGone() {
        forwards.end(ID);

        assertThat(asked).singleElement().asString().contains(ID).contains("kill");
        assertThatThrownBy(() -> forwards.end("web*"))
                .as("a name would end others' listeners")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> forwards(new ContainerException("gone")).end(ID))
                .doesNotThrowAnyException();
    }
}
