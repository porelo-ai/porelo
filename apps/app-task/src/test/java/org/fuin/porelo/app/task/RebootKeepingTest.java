package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests {@link RebootKeeping} alone, over fake ports. */
class RebootKeepingTest {

    private final List<String> seen = new ArrayList<>();

    private String unkept = "";

    private String mcpUnkept = "";

    private boolean stateUnwritable;

    private StepOutcome<RebootKept> keep(final String mcpToken, final RecordedNotices notices) {
        return new RebootKeeping(
                        new RebootKeeping.Ports() {
                            @Override
                            public void writeResumeRecord(final StartNotices said) {
                                seen.add("resume record");
                            }

                            @Override
                            public void saveState() {
                                seen.add("state");
                                if (stateUnwritable) {
                                    throw new IllegalStateException("marker unwritable");
                                }
                            }

                            @Override
                            public String keepTokens() {
                                seen.add("tokens");
                                return unkept;
                            }

                            @Override
                            public String keepMcpKey(final String key) {
                                seen.add("mcp key " + key);
                                return mcpUnkept;
                            }
                        })
                .run(new RebootToKeep(mcpToken), notices);
    }

    @Test
    void whatIsKeptSaysNothingAndKeepsInTheOrderOfTheStart() {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<RebootKept> outcome = keep("key", notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).isEmpty();
        assertThat(seen).containsExactly("resume record", "state", "tokens", "mcp key key");
    }

    @Test
    void tokensThatCouldNotBeKeptAreSaidAndTheTaskRuns() {
        unkept = "the vault is not reachable";
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<RebootKept> outcome = keep(null, notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(notices.lines).containsExactly("reboot    the vault is not reachable");
        assertThat(seen).containsExactly("resume record", "state", "tokens");
    }

    @Test
    void anMcpKeyThatCouldNotBeKeptIsSaidAfterTheTokens() {
        unkept = "tokens marker";
        mcpUnkept = "key marker";
        final RecordedNotices notices = new RecordedNotices();

        keep("key", notices);

        assertThat(notices.lines)
                .containsExactly("reboot    tokens marker", "mcp       key marker");
    }

    @Test
    void aDescriptionThatCannotBeWrittenEndsTheStepBeforeAnyTokenIsKept() {
        stateUnwritable = true;

        assertThatThrownBy(() -> keep("key", new RecordedNotices()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("marker unwritable");

        assertThat(seen).containsExactly("resume record", "state");
    }
}
