package org.fuin.porelo.acceptance;

import java.io.IOException;

/**
 * What {@code porelo agents --json} answers about one installed agent: its entry under {@code
 * agents[]}, found by its {@code name}.
 *
 * <p>Exit zero is required: a broken package on the test machine is a real fault, never a reason to
 * read less.
 */
final class AgentsAnswer {

    /** The command every agent fact is read from. */
    static final String COMMAND = "porelo agents --json";

    /** The option every scenario that starts a task gives: the suite drives the stub alone. */
    static final String STUB_OPTION = "--agent stub";

    /** The stub's name, as its option gives it, so the suite names its agent in one place. */
    static final String STUB = STUB_OPTION.substring("--agent ".length());

    private AgentsAnswer() {}

    /**
     * Asks the machine for one agent's entry.
     *
     * @param world The scenario.
     * @param agent The agent's name.
     * @return Its entry.
     * @throws IOException If the machine cannot be reached.
     */
    static JsonAnswer ask(World world, String agent) throws IOException {
        return entry(JsonAnswer.ask(world, COMMAND), agent);
    }

    /**
     * Finds one agent's entry in an answer.
     *
     * @param agents What {@code porelo agents --json} answered.
     * @param agent The agent's name.
     * @return Its entry.
     */
    static JsonAnswer entry(JsonAnswer agents, String agent) {
        return agents.entry("agents", "name", agent)
                .orElseThrow(() -> agents.failure("agents", "has no entry whose name is " + agent));
    }
}
