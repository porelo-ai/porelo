package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.machines.Ssh;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ContainerRuntimeSteps}, its scripts run here in a home of the test's own. */
class ContainerRuntimeStepsTest {

    @TempDir private Path home;

    @Test
    void podmanUsesTheInstalledRuntime() throws Exception {
        assertThat(ContainerRuntimeSteps.configure())
                .contains("/usr/lib/porelo-gvisor/current", "[engine.runtimes]", "ignore-cgroups");
        final LocalScript script = new LocalScript(home);
        final Ssh.Output prepared = script.run(ContainerRuntimeSteps.configure());
        assertThat(prepared.status()).as(prepared.all()).isZero();
        final Path conf =
                home.resolve(
                        "config/containers/containers.conf.d/90-porelo-acceptance-runtime.conf");
        assertThat(conf).content().contains("runsc = [\"/usr/lib/porelo-gvisor/current/runsc\"]");
        assertThat(script.run(ContainerRuntimeSteps.RESTORE).status()).isZero();
        assertThat(conf).doesNotExist();
    }

    @Test
    void theStartNamesNoAgentAndNothingOnlyAnAgentUses() {
        assertThat(ContainerRuntimeSteps.startCommand("plain", "netheld"))
                .isEqualTo(
                        "timeout 900 porelo task start 'plain' --project 'netheld' --repository"
                                + " 'netheld' --no-agent --detach --json");
    }

    @Test
    void theStartedTaskHasTheStateDirectoryItsScriptsName() {
        final String answer = Recorded.answer("task-start.json");

        assertThat(ContainerRuntimeSteps.started(new Ssh.Output(answer, "a notice", 0)))
                .hasValueSatisfying(
                        task -> {
                            assertThat(task.container()).isEqualTo("porelo-live_live");
                            assertThat(task.state())
                                    .as("what {state} stands for")
                                    .isEqualTo("/run/user/1000/porelo/tasks/porelo-live_live");
                            assertThat(task.said()).contains("a notice");
                        });
        assertThat(ContainerRuntimeSteps.started(new Ssh.Output("", "refused", 70))).isEmpty();
    }
}
