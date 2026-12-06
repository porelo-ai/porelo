package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.machines.Ssh;
import org.junit.jupiter.api.Test;

/** Tests for how the kit removes the projects it made at the end of a run. */
class ProjectRemovalTest {

    private static final Map<String, List<String>> MADE =
            Map.of(
                    "porelo", List.of("a1", "a2"),
                    "accept2", List.of("b1"),
                    "accept3", List.of("c1", "c2", "c3"));

    private static final Ssh.Output DONE = new Ssh.Output("", "", 0);

    // Harm: the accounts' removals one after another held every leg's parallel pass minutes past
    // its last scenario, and the leg ran into its time limit.
    @Test
    void theAccountsRemoveTheirProjectsAtTheSameTime() {
        final CountDownLatch everyAccountStarted = new CountDownLatch(MADE.size());
        final Set<String> started = ConcurrentHashMap.newKeySet();
        final Set<String> overlapped = ConcurrentHashMap.newKeySet();
        TerminalSteps.removeEachAccountsProjects(
                MADE,
                account ->
                        command -> {
                            if (started.add(account)) {
                                everyAccountStarted.countDown();
                                if (awaited(everyAccountStarted)) {
                                    overlapped.add(account);
                                }
                            }
                            return DONE;
                        });

        assertThat(overlapped)
                .as("each account's removal runs while every other account's has begun")
                .isEqualTo(MADE.keySet());
    }

    // Harm: the connections are closed as soon as the removal returns, so one still removing then
    // leaves its project on the machine for the pass that runs alone afterwards.
    @Test
    void returnsOnlyOnceEveryAccountsLastCommandHasEnded() {
        final List<String> ended = new CopyOnWriteArrayList<>();
        TerminalSteps.removeEachAccountsProjects(
                MADE,
                account ->
                        command -> {
                            if (command.equals("rm -rf -- ~/'c3'")) {
                                pause();
                            }
                            ended.add(account + ": " + command);
                            return DONE;
                        });

        assertThat(ended)
                .as("every command of every account had ended when the removal returned")
                .hasSize(12)
                .contains("accept3: rm -rf -- ~/'c3'");
    }

    // Harm: one account that cannot be reached, or one project whose removal fails, left other
    // projects on the machine, where the pass that runs alone afterwards sees them.
    @Test
    void oneFailureLeavesEveryOtherProjectToBeRemoved() {
        final List<String> run = new CopyOnWriteArrayList<>();
        TerminalSteps.removeEachAccountsProjects(
                MADE,
                account -> {
                    if (account.equals("porelo")) {
                        throw new IOException("unreachable");
                    }
                    return command -> {
                        run.add(account + ": " + command);
                        if (account.equals("accept2")) {
                            return new Ssh.Output("", "refused", 1);
                        }
                        if (command.equals("porelo project remove 'c2' --force")) {
                            throw new IllegalStateException("broken");
                        }
                        return DONE;
                    };
                });

        assertThat(run)
                .as("every reachable account's projects are removed, past a failing one too")
                .containsExactlyInAnyOrder(
                        "accept2: porelo project remove 'b1' --force",
                        "accept2: rm -rf -- ~/'b1'",
                        "accept3: porelo project remove 'c1' --force",
                        "accept3: rm -rf -- ~/'c1'",
                        "accept3: porelo project remove 'c2' --force",
                        "accept3: porelo project remove 'c3' --force",
                        "accept3: rm -rf -- ~/'c3'");
    }

    private static boolean awaited(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(300);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
