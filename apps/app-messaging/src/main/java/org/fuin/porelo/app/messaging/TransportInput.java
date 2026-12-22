package org.fuin.porelo.app.messaging;

import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.messaging.transport.Input;
import org.fuin.porelo.core.process.Command;
import org.jspecify.annotations.Nullable;

/**
 * How a transport is handed what Porelo kept for it: on its standard input, as one object, when it
 * says in {@code describe} that it takes its secrets so; otherwise as before, the settings alone on
 * its input and the secrets in its environment, where another process of the account can read them.
 */
public final class TransportInput {

    /** What a transport that takes its secrets on its input says in {@code describe}. */
    public static final String ON_INPUT = "input";

    /**
     * How {@link TransportDescription} records it among what the transport takes: a name no option
     * can have, so an option a transport lists is never read as this claim.
     */
    public static final String INPUT = "secrets:input";

    private TransportInput() {}

    /**
     * Hands a transport its settings and secrets the way it takes them.
     *
     * @param command The verb, with its arguments.
     * @param described What the transport said about itself.
     * @param settings What the project says to the transport, for a lifecycle verb; {@code null}
     *     for a verb that takes none.
     * @param secrets What Porelo kept for it, the whole map; empty when it kept none.
     * @return The command to run.
     */
    static Command handed(
            Command command,
            TransportDescription described,
            @Nullable Map<String, Object> settings,
            Map<String, String> secrets) {
        if (TransportDescription.UNKNOWN.equals(described)) {
            // It could not be asked, so how it takes them is unknown; in its environment another
            // process of the account reads them. Its verb runs without them and fails instead.
            return settings == null ? command : command.withInput(Json.write(settings));
        }
        if (described.takes(INPUT)) {
            if (settings == null && secrets.isEmpty()) {
                return command;
            }
            return command.withInput(
                    Input.builder()
                            .settings(settings)
                            .secrets(secrets.isEmpty() ? null : secrets)
                            .build()
                            .toJson());
        }
        final Command withSettings =
                settings == null ? command : command.withInput(Json.write(settings));
        return secrets.isEmpty() ? withSettings : withSettings.withEnvironment(secrets);
    }
}
