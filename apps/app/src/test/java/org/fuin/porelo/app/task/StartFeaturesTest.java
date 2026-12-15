package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start, first or bringing a task back, asks whether it runs on a host before it checks the
 * host's forge. Harm guarded: a machine whose installation kind cannot be read starts the task as
 * on no host, so a host's forge being taken out goes unchecked.
 */
class StartFeaturesTest {

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), args -> 0);
    }

    private FeatureLocks noFeatures() throws Exception {
        return FeatureLocks.at(Files.createDirectories(dir.resolve("features")));
    }

    @Test
    void aMachineWhoseKindCannotBeReadRefusesTheStartNamingWhy() throws Exception {
        final PoreloContext context = context();
        HostKinds.record(context.paths().hostDirectory(), "server");
        final HostPerson host = HostKinds.reading(context, dir.resolve("helper"));

        assertThat(StartFeatures.refusal(noFeatures(), host::present))
                .hasValueSatisfying(
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(StartRefusal.HOST_REFUSED);
                            assertThat(refused.nothingCreated()).isTrue();
                            assertThat(refused.detail())
                                    .singleElement()
                                    .asString()
                                    .startsWith("whether this machine is a host cannot be said")
                                    .contains("installation server is neither local nor host");
                        });
    }

    @Test
    void aHostDirectoryWithoutItsRecordStartsAsNoHost() throws Exception {
        // As the host installation leaves it after its down and during its up.
        final PoreloContext context = context();
        Files.createDirectories(context.paths().hostDirectory());
        final HostPerson host = HostKinds.reading(context, dir.resolve("helper"));

        assertThat(StartFeatures.refusal(noFeatures(), host::present)).isEmpty();
    }
}
