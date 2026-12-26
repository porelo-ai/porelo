package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Harm: a worker an adapter left goes on with the token it was given. */
class ProcessGroupTest {

    @ParameterizedTest
    @EnumSource(names = {"LINUX", "MACOS"})
    void aWorkerWhoseParentHasEndedIsEndedWithTheGroup(final HostSystem system) throws Exception {
        final Process leader =
                new ProcessBuilder(
                                ProcessGroup.leading(
                                        List.of(
                                                "/bin/sh",
                                                "-c",
                                                "sleep 60 >/dev/null 2>&1 & echo $!; echo $$"),
                                        system))
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        final ProcessHandle worker;
        try (BufferedReader said = leader.inputReader()) {
            worker = ProcessHandle.of(Long.parseLong(said.readLine())).orElseThrow();
            assertThat(Long.parseLong(said.readLine()))
                    .as("the program keeps the id it was started under")
                    .isEqualTo(leader.pid());
        }
        assertThat(leader.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(worker.isAlive()).as("the worker outlives its parent").isTrue();

        ProcessGroup.end(leader.pid());

        worker.onExit().get(10, TimeUnit.SECONDS);
        assertThat(worker.isAlive()).isFalse();
    }
}
