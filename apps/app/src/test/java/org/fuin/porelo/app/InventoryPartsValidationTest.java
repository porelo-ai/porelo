package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.DefaultProjectUpkeep;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Missing parts are refused at composition, with the component name in the failure. */
class InventoryPartsValidationTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void eachMissingComponentIsNamedAtConstruction(final int selected, @TempDir Path dir)
            throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Record parts =
                List.of(
                                ProjectInventory.Parts.of(context),
                                TaskInventory.Parts.of(context),
                                AgentEnding.Parts.of(context),
                                AgentWaiting.Parts.of(context),
                                DefaultProject.Parts.of(context),
                                DefaultProjectUpkeep.Parts.of(context),
                                HandIns.Parts.of(context),
                                ProjectSource.Parts.of(context))
                        .get(selected);
        final var components = parts.getClass().getRecordComponents();
        final Class<?>[] types = new Class<?>[components.length];
        final Object[] supplied = new Object[components.length];
        for (int index = 0; index < components.length; index++) {
            types[index] = components[index].getType();
            supplied[index] = components[index].getAccessor().invoke(parts);
        }
        final var constructor = parts.getClass().getConstructor(types);
        for (int index = 0; index < components.length; index++) {
            final Object[] missing = supplied.clone();
            missing[index] = null;
            assertThatThrownBy(() -> constructor.newInstance(missing))
                    .as("%s.%s", parts.getClass().getName(), components[index].getName())
                    .cause()
                    .isInstanceOf(NullPointerException.class)
                    .hasMessage(components[index].getName());
        }
    }
}
