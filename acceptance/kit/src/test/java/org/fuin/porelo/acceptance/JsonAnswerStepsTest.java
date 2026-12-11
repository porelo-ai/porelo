package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.machines.Ssh;
import org.junit.jupiter.api.Test;

/** Tests for the two steps that read the last command's JSON answer by path. */
class JsonAnswerStepsTest {

    private static JsonAnswerSteps after(String out) {
        final World world = new World();
        world.output(new Ssh.Output(out, "", 0));
        return new JsonAnswerSteps(world);
    }

    @Test
    void equalToPassesOnTheValueAndFailsOnAnother() {
        final JsonAnswerSteps steps = after(Recorded.answer("agents.json"));

        assertThatCode(() -> steps.hasEqualTo("agents[1].defaultProvider", "provider-a"))
                .doesNotThrowAnyException();
        assertThatCode(() -> steps.hasEqualTo("agents[1].signed_in", "true"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> steps.hasEqualTo("agents[1].defaultProvider", "provider-b"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(
                        "agents[1].defaultProvider is \"provider-a\", not \"provider-b\"");
    }

    @Test
    void equalToFailsNamingAMissingPath() {
        final JsonAnswerSteps steps = after(Recorded.without("agents.json", "defaultProvider"));

        assertThatThrownBy(() -> steps.hasEqualTo("agents[1].defaultProvider", "provider-a"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no agents[1].defaultProvider");
    }

    @Test
    void equalToFailsOnAnAnswerThatIsNoJson() {
        final JsonAnswerSteps steps = after("stub   provider: provider-a (default)\n");

        assertThatThrownBy(() -> steps.hasEqualTo("agents[1].defaultProvider", "provider-a"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("did not answer JSON")
                .hasMessageContaining("provider: provider-a (default)");
    }

    @Test
    void noEntryPassesWhenNoneMatchesAndFailsWhenOneDoes() {
        final JsonAnswerSteps steps = after(Recorded.answer("task-list.json"));

        assertThatCode(() -> steps.hasNoEntry("tasks", "task", "gone")).doesNotThrowAnyException();
        assertThatThrownBy(() -> steps.hasNoEntry("tasks", "project", "rests"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("tasks has an entry whose project is \"rests\"");
    }

    @Test
    void noEntryFailsNamingAMissingPathOrKey() {
        final JsonAnswerSteps steps = after(Recorded.answer("task-list.json"));

        assertThatThrownBy(() -> steps.hasNoEntry("rows", "task", "gone"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no rows");
        assertThatThrownBy(
                        () ->
                                after(Recorded.without("task-list.json", "task"))
                                        .hasNoEntry("tasks", "task", "gone"))
                .as("entries that lost the key would pass whatever they held")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no tasks[0].task");
    }

    @Test
    void noEntryFailsWhenThePathNamesNoArray() {
        final JsonAnswerSteps steps = after(Recorded.answer("task-list.json"));

        assertThatThrownBy(() -> steps.hasNoEntry("startsHeld", "task", "gone"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("startsHeld names a boolean, not an array");
    }

    @Test
    void noEntryFailsOnAnAnswerThatIsNoJson() {
        final JsonAnswerSteps steps = after("NAME  PROJECT\nprobe default\n");

        assertThatThrownBy(() -> steps.hasNoEntry("tasks", "task", "probe"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("did not answer JSON")
                .hasMessageContaining("probe default");
    }

    @Test
    void equalToHidesASecretInTheValueItFound() {
        final World world = new World();
        world.remember("KEY", "sk-hidden-0123");
        world.output(new Ssh.Output("{\"said\":\"sk-hidden-0123\"}", "", 0));

        assertThatThrownBy(() -> new JsonAnswerSteps(world).hasEqualTo("said", "other"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("is \"<value of KEY>\", not \"other\"")
                .hasMessageNotContaining("sk-hidden-0123");
    }
}
