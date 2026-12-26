package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link LaunchOptions}: a launch's options are checked as they are given, in the order
 * they are given, so a start keyed and drawn from a stock is refused before anything of it is made.
 */
class LaunchOptionsTest {

    private static LaunchRequest.Builder request() {
        return LaunchRequest.builder()
                .task("marker")
                .projectFile(Path.of("porelo.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60);
    }

    @Test
    void anEmptyKeyIsNoKeySoAStartFromAStockIsRefusedForWantingOne() {
        final LaunchOptions.Builder options = LaunchOptions.builder(request().build()).keyedBy("");

        assertThatThrownBy(() -> options.certifiedAhead("review"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a start that draws its key from a stock needs a caller key");
    }

    @Test
    void aStartFromAStockWithoutAnyKeyIsRefused() {
        final LaunchOptions.Builder options = LaunchOptions.builder(request().build());

        assertThatThrownBy(() -> options.certifiedAhead("review"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a start that draws its key from a stock needs a caller key");
    }

    @Test
    void aKeyThatCannotBeKeptIsRefused() {
        final LaunchOptions.Builder options = LaunchOptions.builder(request().build());

        assertThatThrownBy(() -> options.keyedBy("marker\u0007"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the caller's key holds a control character");
    }

    @Test
    void aStartFromAStockThatNamesItsTaskIsRefused() {
        final LaunchOptions.Builder options =
                LaunchOptions.builder(request().named("marker").build()).keyedBy("key");

        assertThatThrownBy(() -> options.certifiedAhead("review"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "a start that draws its key from a stock takes no task name: the key"
                                + " names the task");
    }

    @Test
    void aKeyedStartFromAStockKeepsItsKeyAndPurpose() {
        final LaunchOptions options =
                LaunchOptions.builder(request().build())
                        .keyedBy("key")
                        .certifiedAhead("review")
                        .build();

        assertThat(options.callerKey()).isEqualTo("key");
        assertThat(options.certifiedAhead()).isEqualTo("review");
    }

    @Test
    void aReadTaskThatIsNoTasksNameIsRefused() {
        final LaunchOptions.Builder options = LaunchOptions.builder(request().build());
        final TaskParts.Asked asked =
                new TaskParts.Asked(null, List.of("no name"), null, false, false, false, false);
        final StartParts taken = new StartParts(asked, asked.atOwnWork(), null);

        assertThatThrownBy(() -> options.at(taken))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("'no name' is no task's name");
    }

    @Test
    void aLaunchNobodyConfiguredWorksOnItsOwnAndAsksNobody() {
        final LaunchOptions options = LaunchOptions.builder(request().build()).build();

        assertThat(options.callerKey()).isNull();
        assertThat(options.certifiedAhead()).isNull();
        assertThat(options.startParts()).isEqualTo(StartParts.ownWork());
        assertThat(options.reads()).isEmpty();
        assertThat(options.runPlace()).isNull();
        assertThat(options.offer()).isSameAs(org.fuin.porelo.app.account.Offer.NOBODY);
        assertThat(options.leavingDefault()).isSameAs(org.fuin.porelo.app.account.Offer.NOBODY);
        assertThat(options.runStarts()).isSameAs(TaskLaunch.RunStarts.NONE);
    }
}
