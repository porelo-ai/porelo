package org.fuin.porelo.app.task;

/**
 * Keeps what brings the task back after a reboot: its resume record, its description and its
 * tokens. A task that cannot keep them runs, and says so.
 */
final class RebootKeeping implements LaunchStep<RebootToKeep, RebootKept> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Writes down how to bring back what the start started.
         *
         * @param notices Where a failure is said.
         */
        void writeResumeRecord(StartNotices notices);

        /** Saves the task's description and records where a reboot does not reach. */
        void saveState();

        /**
         * Keeps the task's tokens in the vault.
         *
         * @return Why they could not be kept, or empty.
         */
        String keepTokens();

        /**
         * Keeps the key of the task's MCP endpoint in the vault.
         *
         * @param key The key.
         * @return Why it could not be kept, or empty.
         */
        String keepMcpKey(String key);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    RebootKeeping(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<RebootKept> run(final RebootToKeep input, final StartNotices notices) {
        ports.writeResumeRecord(notices);
        // What brings it back after a reboot: its description and records saved where a reboot
        // does not reach, and its two tokens in the vault.
        ports.saveState();
        final String unkept = ports.keepTokens();
        if (!unkept.isEmpty()) {
            LaunchStep.say(notices, "reboot    " + unkept);
        }
        final String mcpToken = input.mcpToken();
        if (mcpToken != null) {
            // Again, now that its container exists: a start beside this one that kept its tokens
            // before then pruned the key as a gone task's.
            final String mcpUnkept = ports.keepMcpKey(mcpToken);
            if (!mcpUnkept.isEmpty()) {
                LaunchStep.say(notices, "mcp       " + mcpUnkept);
            }
        }
        return new StepOutcome.GoOn<>(new RebootKept());
    }
}
