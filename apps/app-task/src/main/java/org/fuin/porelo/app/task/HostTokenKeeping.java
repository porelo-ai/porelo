package org.fuin.porelo.app.task;

import org.fuin.porelo.app.certify.TaskCertification;
import org.jspecify.annotations.Nullable;

/**
 * Keeps a host's task key and forge token, and the certificate past the task: a start refused here
 * is removed rather than kept, since nobody worked in it yet.
 *
 * <p>A host's two refusals, its kept key and its forge token, come before anything records the task
 * as one to bring back: refused after, the next start resumed it without either.
 */
final class HostTokenKeeping implements LaunchStep<HostTokensToKeep, HostTokensKept> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Says whether a start that fails now removes its container rather than keeping it.
         *
         * @param discarding Whether it is removed.
         */
        void discarding(boolean discarding);

        /**
         * Keeps the task's signing key in the vault.
         *
         * @param issued The certificate the task was issued.
         * @return Why it could not be kept, or empty.
         */
        String keepSigning(TaskCertification.Issued issued);

        /**
         * Tells whether this host makes a forge token for a task.
         *
         * @return Whether the host's person is present.
         */
        boolean hostPresent();

        /**
         * Asks the host for the task's forge token and keeps it in the vault.
         *
         * @param certificate The task's certificate line, or {@code null} for the host's test mode.
         * @return Why the token could not be kept, or empty.
         * @throws org.fuin.porelo.app.messaging.HostPerson.Refused When the host refuses to make
         *     it.
         */
        String keepForgeToken(@Nullable String certificate);

        /**
         * Keeps the certificate past the task.
         *
         * @param issued The certificate the task was issued.
         * @throws java.io.IOException When it cannot be kept.
         */
        void keepCertificate(TaskCertification.Issued issued) throws java.io.IOException;

        /**
         * Tells whether the start goes on without a certificate, saying what it must.
         *
         * @param notices Where it says it.
         * @return Whether it goes on.
         */
        boolean startsUncertified(StartNotices notices);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    HostTokenKeeping(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<HostTokensKept> run(
            final HostTokensToKeep input, final StartNotices notices) {
        final TaskCertification.Issued issued = input.issued();
        ports.discarding(true);
        if (issued != null) {
            // Without its key in the vault the gate cannot sign: say so, as for the tokens.
            final String unsigned = ports.keepSigning(issued);
            if (!unsigned.isEmpty()) {
                LaunchStep.say(notices, "signing   " + unsigned);
            }
            // Taken only once its key is kept, which is what has a removal end it: taken earlier,
            // a start that failed on the way left it live until its certificate ran out.
            if (input.hasWorkspace() && ports.hostPresent() && !input.noAgent()) {
                if (!unsigned.isEmpty()) {
                    throw new TaskCertification.Refused(
                            "this host makes a task's forge token only when the task's key is"
                                    + " kept, which is how its removal ends the token: "
                                    + unsigned);
                }
                said(notices, ports.keepForgeToken(issued.certificate().line()));
            }
            // Kept past the task, so a signature by its plain key is traced to whoever vouched.
            try {
                ports.keepCertificate(issued);
            } catch (java.io.IOException ex) {
                LaunchStep.say(
                        notices, "trace     the certificate is not kept: " + ex.getMessage());
            }
        } else if (input.hasWorkspace()
                && ports.hostPresent()
                && !input.noAgent()
                && ports.startsUncertified(notices)) {
            // The host's test mode, said and agreed to above: an empty input asks for it, and the
            // host refuses it unless its root's switch holds.
            said(notices, ports.keepForgeToken(null));
        }
        ports.discarding(false);
        return new StepOutcome.GoOn<>(new HostTokensKept());
    }

    private static void said(final StartNotices notices, final String unkeptToken) {
        if (!unkeptToken.isEmpty()) {
            LaunchStep.say(notices, "forge     " + unkeptToken);
        }
    }
}
