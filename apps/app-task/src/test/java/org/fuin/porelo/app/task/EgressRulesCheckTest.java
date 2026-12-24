package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.HostEndpoint;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The check of a task's loaded egress rules over a fake enforcement: a difference, a task not found
 * running and a handle that could not list each refuse with lines a person reads, kept in the
 * task's hooks log too; rules that are the prepared ones refuse nothing.
 */
class EgressRulesCheckTest {

    private static final String CONTAINER = "porelo-uc-1";

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    private static final EgressRules RULES =
            new EgressRules(
                    SecurityClass.GUARDED,
                    List.of(
                            new HostEndpoint(
                                    "gate", "169.254.1.2", 3000, Destination.Protocol.TCP)),
                    "169.254.1.2",
                    List.of(),
                    List.of("192.168.1.1"),
                    List.of("example.test"),
                    List.of());

    @TempDir Path state;

    private final RecordingEnforcement enforcement = new RecordingEnforcement(Path.of("states"));

    private EgressRulesCheck check() {
        return new EgressRulesCheck(enforcement, state, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void rulesThatAreThePreparedOnesRefuseNothingAndWriteNothing() {
        assertThat(check().refused(CONTAINER, RULES)).isEmpty();
        assertThat(enforcement.calls)
                .containsExactly("enforced " + CONTAINER, "verify " + CONTAINER);
        assertThat(state.resolve(EgressRulesCheck.HOOKS_LOG)).doesNotExist();
    }

    @Test
    void eachDifferenceIsALineOfItsOwnInTheOutputAndInTheHooksLog() throws Exception {
        enforcement.differences =
                List.of(
                        "missing: ip daddr 169.254.1.2 tcp dport 443 accept",
                        "not decided: ip daddr 0.0.0.0/0 accept");

        final List<String> refused = check().refused(CONTAINER, RULES);

        assertThat(refused)
                .containsExactly(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " differ: missing: ip daddr 169.254.1.2 tcp dport 443 accept",
                        "the egress rules loaded in "
                                + CONTAINER
                                + " differ: not decided: ip daddr 0.0.0.0/0 accept",
                        "check this machine with 'porelo doctor'; the same lines are in "
                                + state.resolve("hooks.log"));
        assertThat(Files.readAllLines(state.resolve("hooks.log")))
                .containsExactly(
                        NOW
                                + " egress verify the egress rules loaded in "
                                + CONTAINER
                                + " differ: missing: ip daddr 169.254.1.2 tcp dport 443 accept",
                        NOW
                                + " egress verify the egress rules loaded in "
                                + CONTAINER
                                + " differ: not decided: ip daddr 0.0.0.0/0 accept");
        assertThat(
                        java.nio.file.attribute.PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(state.resolve("hooks.log"))))
                .as("the account's own, as the hooks keep it")
                .isEqualTo("rw-------");
    }

    @Test
    void aResumeComparesWithTheRulesItsStartRecordedInItsState() {
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");

        assertThat(check().refusedAgainstRecord(CONTAINER))
                .first()
                .isEqualTo(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " differ: not decided: ip daddr 0.0.0.0/0 accept");
        assertThat(enforcement.calls).contains("verify " + CONTAINER + " ruleset.nft");
    }

    @Test
    void aTaskNotFoundRunningIsRefusedAsNotRunningNeverAsVerified() {
        enforcement.running = false;

        assertThat(check().refused(CONTAINER, RULES))
                .first()
                .isEqualTo(
                        CONTAINER
                                + " is not running, so its egress rules were not verified and"
                                + " nothing was handed on");
    }

    @Test
    void aHandleThatCannotBeRebuiltIsARefusalNotAnError() {
        enforcement.lost = "the process of " + CONTAINER + " cannot be found though it runs";

        assertThat(check().refused(CONTAINER, RULES))
                .first()
                .isEqualTo(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " could not be verified: the process of "
                                + CONTAINER
                                + " cannot be found though it runs");
    }

    @Test
    void aRuntimeThatCannotAnswerForTheTaskIsARefusalNotAnError() {
        enforcement.failing =
                new org.fuin.porelo.runtime.ContainerException(
                        "podman did not answer for " + CONTAINER);

        assertThat(check().refusedAgainstRecord(CONTAINER))
                .containsExactly(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " could not be verified: podman did not answer for "
                                + CONTAINER,
                        "check this machine with 'porelo doctor'; the same lines are in "
                                + state.resolve("hooks.log"));
    }

    @Test
    void aProcessThatChangedUnderTheListingIsARefusalNotAnError() {
        enforcement.unverifiable = "the process of " + CONTAINER + " is not the one that started";

        assertThat(check().refusedAgainstRecord(CONTAINER))
                .first()
                .asString()
                .contains("could not be verified: the process of " + CONTAINER);
    }
}
