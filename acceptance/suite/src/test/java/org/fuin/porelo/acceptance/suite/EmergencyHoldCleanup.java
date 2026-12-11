package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import java.io.IOException;
import org.fuin.porelo.acceptance.World;
import org.fuin.porelo.machines.Ssh;

/**
 * Keeps an emergency stop's hold from reaching another scenario: every later unattended start of
 * the account would be refused while it stands.
 */
public final class EmergencyHoldCleanup {

    private final Script script;

    /** Creates the hook with the scenario's connection. */
    public EmergencyHoldCleanup(World world) {
        this(world::run);
    }

    EmergencyHoldCleanup(Script script) {
        this.script = script;
    }

    /** Lifts the hold even when an earlier step failed. */
    @After("@emergency-hold")
    public void liftTheHold() throws IOException {
        final Ssh.Output lifted = script.run("porelo lift emergency");
        assertThat(lifted.status())
                .as("could not lift the emergency stop's hold:%n%s", lifted.all())
                .isZero();
    }

    @FunctionalInterface
    interface Script {
        Ssh.Output run(String command) throws IOException;
    }
}
