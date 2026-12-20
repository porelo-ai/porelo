package org.fuin.porelo.app.messaging;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.kernel.ConversationName;
import org.fuin.porelo.core.project.Project;

/**
 * One conversation of a project, which its tasks name when they start. The same name in two
 * projects is two conversations, so nothing is ever kept or looked up by the name alone.
 *
 * @param project The project every task of it belongs to.
 * @param name The conversation's name within the project.
 */
public record Chat(String project, String name) {

    /** Refuses a name that could lead out of the project's own entries and files. */
    public Chat {
        if (!project.matches(Project.NAME_PATTERN)) {
            throw new IllegalArgumentException("'" + project + "' is no project's name");
        }
        ConversationName.check(name);
    }

    /**
     * Returns the scope its relay's secrets are kept under, beside the account's and the tasks'.
     */
    String scope() {
        return scopes(project) + name;
    }

    /** Returns what the scope of every conversation of a project begins with. */
    static String scopes(final String project) {
        return "project/" + project + "/";
    }

    /** Returns its file in a directory that holds one for each conversation. */
    Path file(final Path directory) {
        return directory.resolve(project).resolve(name + ".json");
    }

    /** Returns a transport's verb for this conversation, with what follows. */
    List<String> verb(final String verb, final String... rest) {
        final List<String> arguments =
                new java.util.ArrayList<>(
                        List.of(verb, "--project", project, "--conversation", name));
        arguments.addAll(List.of(rest));
        return arguments;
    }

    /** Names it for a person. */
    @Override
    public String toString() {
        return "conversation '" + name + "' of " + project;
    }
}
