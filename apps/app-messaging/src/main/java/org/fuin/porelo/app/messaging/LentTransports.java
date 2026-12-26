package org.fuin.porelo.app.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.core.project.Project;

/** What a project's transports are lent on this machine, as {@code porelo project show} says it. */
public final class LentTransports {

    private LentTransports() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Names, for each transport the project gives settings, the instances a credential is lent at,
     * as the installed transport says when asked its settings. A transport that is not installed,
     * offers no settings or names none lends nothing and is left out.
     *
     * @param read The project file.
     * @param context The machine.
     * @return Transport name to what it is lent, each by the name its describe gives, as the
     *     credential's instance {@code <transport>@<instance>}; sorted.
     */
    public static Map<String, Map<String, String>> lent(
            final Project read, final PoreloContext context) {
        final Map<String, Map<String, String>> shown = new TreeMap<>();
        final TransportLifecycle lifecycle =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));
        for (final Map.Entry<String, Object> each : read.mail().transports().entrySet()) {
            final Map<String, Object> settings = new LinkedHashMap<>();
            if (each.getValue() instanceof Map<?, ?> declared) {
                declared.forEach((key, value) -> settings.put(String.valueOf(key), value));
            }
            try {
                final var said = lifecycle.settings(each.getKey(), settings);
                if (said != null && !said.lent().isEmpty()) {
                    final Map<String, String> instances = new TreeMap<>();
                    said.lent()
                            .forEach(
                                    (name, address) ->
                                            instances.put(name, each.getKey() + "@" + address));
                    shown.put(each.getKey(), instances);
                }
            } catch (final TransportLifecycle.Refused ex) {
                // Said where the settings are checked; here only what is lent is shown.
            }
        }
        return shown;
    }
}
