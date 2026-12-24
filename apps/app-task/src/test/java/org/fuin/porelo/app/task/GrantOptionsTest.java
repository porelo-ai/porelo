package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.ToolRelease;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** What a person types of a task's grants is what the start asks for, or is refused. */
class GrantOptionsTest {

    private static GrantOptions typed(final String... arguments) {
        final GrantOptions options = new GrantOptions();
        CommandLine.populateCommand(options, arguments);
        return options;
    }

    @Test
    void everyOptionOfOneServiceIsOneGrant() {
        assertThat(
                        typed(
                                        "--grant-tool=svc-a=get=it",
                                        "--grant-tool=svc-a=b",
                                        "--grant-pattern=svc-a=set.*",
                                        "--grant-access=svc-b=read")
                                .grants())
                .isEqualTo(
                        Map.of(
                                "svc-a",
                                ToolRelease.of(
                                        Map.of(
                                                "tools", List.of("get=it", "b"),
                                                "patterns", List.of("set.*"))),
                                "svc-b",
                                ToolRelease.of(Map.of("access", "read"))));
        assertThat(typed().grants()).as("none typed is none named").isNull();
    }

    @Test
    void oneThatNamesNoServiceOrNoValueOfItsKindIsRefused() {
        Map.of(
                        "--grant-tool=svc-a", "--grant-tool takes <service>=<value>",
                        "--grant-tool==a", "--grant-tool takes <service>=<value>",
                        "--grant-access=svc-a=", "--grant-access takes <service>=<value>",
                        "--grant-access=svc-a=admin", "takes read or write, not admin",
                        "--grant-pattern=svc-a=set(", "no regular expression")
                .forEach(
                        (option, message) ->
                                assertThatThrownBy(() -> typed(option).grants())
                                        .as(option)
                                        .isInstanceOf(IllegalArgumentException.class)
                                        .hasMessageContaining(message));
        assertThatThrownBy(
                        () ->
                                typed("--grant-access=svc-a=read", "--grant-access=svc-a=write")
                                        .grants())
                .hasMessageContaining("svc-a twice");
    }
}
