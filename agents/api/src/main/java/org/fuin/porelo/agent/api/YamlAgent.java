package org.fuin.porelo.agent.api;

import org.jspecify.annotations.Nullable;

/**
 * Base class for an agent whose definition lives in its own module's resources.
 *
 * <p>The definition is read once, when the class is constructed, so a malformed one fails at
 * discovery rather than in the middle of a task. A subclass supplies its explicit {@link
 * Agent#describe()} and {@link Agent#headlessCommand(RunRequest)} implementations and overrides the
 * optional functions it serves, calling the definition's helpers where they fit.
 */
public abstract class YamlAgent implements Agent {

    private final AgentDefinition definition;

    /**
     * Reads {@code /agent/<name>.yaml} from the subclass's own module.
     *
     * @param name Agent name, which is also the resource name.
     */
    protected YamlAgent(String name) {
        this(name, null);
    }

    /**
     * Reads {@code /agent/<name>.yaml} from the subclass's own module and adds the usage
     * declaration the agent's Java code makes.
     *
     * <p>The declaration is made in one place: a file with a {@code usage:} section beside a Java
     * declaration is refused here, naming the agent.
     *
     * @param name Agent name, which is also the resource name.
     * @param usage The declaration, or {@code null} to take the file's, if it has one.
     * @throws AgentException When the file has a {@code usage:} section and a declaration is given.
     */
    protected YamlAgent(String name, @Nullable UsageDeclaration usage) {
        final AgentDefinition read =
                AgentDefinitionReader.fromResource(getClass(), "/agent/" + name + ".yaml");
        if (usage != null && read.usage() != null) {
            // Two declarations could disagree, and which one porelo observed by would depend on
            // the order they were read in.
            throw new AgentException(
                    "Agent '"
                            + name
                            + "' declares its usage in its definition file and in its code; keep"
                            + " one");
        }
        this.definition = usage == null ? read : read.withUsage(usage);
        if (!this.definition.name().equals(name)) {
            // Otherwise an agent could be discovered under one name and describe itself as another,
            // and the roster would disagree with the file it came from.
            throw new AgentException(
                    "Agent '"
                            + name
                            + "' loads a definition naming itself '"
                            + this.definition.name()
                            + "'");
        }
    }

    @Override
    public final AgentDefinition definition() {
        return definition;
    }

    @Override
    public String toString() {
        return definition.name();
    }
}
