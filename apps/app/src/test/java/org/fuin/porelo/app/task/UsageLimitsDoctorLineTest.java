package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.UsageLimitsProbe;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Doctor asks the agents really installed, as {@code porelo agents --verbose} does. */
class UsageLimitsDoctorLineTest {

    @Test
    void anInstalledAgentWithoutReadUsageIsNamed(@TempDir Path dir) throws Exception {
        final PoreloContext context = StartRunPinTest.context(new FakeCommandRunner(), dir);
        StartRunPinTest.installStub(context);

        assertThat(UsageLimitsProbe.of(context).detail()).isEqualTo("not reported by stub");
    }
}
