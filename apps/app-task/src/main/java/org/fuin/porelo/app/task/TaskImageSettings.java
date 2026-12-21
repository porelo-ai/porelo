package org.fuin.porelo.app.task;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.ImageSettings;
import org.fuin.porelo.runtime.container.TaskImages;

/** Answers what a task's image was built with, from the image its container was made from. */
public final class TaskImageSettings {

    private TaskImageSettings() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads what a task's image recorded.
     *
     * <p>By the id its container holds, since the image's name may name a newer build by now. A
     * runtime without images of its own holds no settings, and the answer is unknown.
     *
     * @param context The machine.
     * @param task The task's container name.
     * @return The answer, as the contract names its fields.
     */
    public static Map<String, Object> read(final PoreloContext context, final String task) {
        final Optional<TaskImages> images = context.images();
        if (images.isEmpty()) {
            return unknown();
        }
        final Optional<String> image = context.containers().imageOf(task).map(found -> found[1]);
        if (image.isEmpty()) {
            return unknown();
        }
        final Optional<ImageSettings> recorded = images.get().settings(image.get());
        return recorded.isEmpty()
                ? unknown()
                : known(recorded.get(), images.get().built(image.get()).orElse(""));
    }

    private static Map<String, Object> known(final ImageSettings settings, final String built) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("known", true);
        answer.put("baseImage", setting(settings.baseImage(), settings.baseImageSource()));
        answer.put("packages", sourced(settings.packages()));
        answer.put("tools", settings(settings.tools(), ImageRecording.PORELO));
        answer.put("lines", sourced(settings.lines()));
        answer.put(
                "agent",
                setting(
                        settings.agent(),
                        settings.agent().isEmpty() ? "" : ImageRecording.AGENT_PACKAGE));
        answer.put("agentVersion", settings.agentVersion());
        answer.put(
                "securityClass", setting(settings.securityClass(), settings.securityClassSource()));
        answer.put("recorded", built);
        // What a repository's own files in 'default' took out of the image, as recorded on it.
        answer.put(
                "removed",
                settings.removed().stream()
                        .<Map<String, Object>>map(
                                each -> Map.of("key", each.value(), "by", each.source()))
                        .toList());
        return answer;
    }

    private static Map<String, Object> unknown() {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("known", false);
        answer.put("baseImage", setting("", ""));
        answer.put("packages", List.of());
        answer.put("tools", List.of());
        answer.put("lines", List.of());
        answer.put("agent", setting("", ""));
        answer.put("agentVersion", "");
        answer.put("securityClass", setting("", ""));
        answer.put("recorded", "");
        answer.put("removed", List.of());
        return answer;
    }

    private static List<Map<String, Object>> sourced(final List<ImageSettings.Sourced> values) {
        return values.stream().map(each -> setting(each.value(), each.source())).toList();
    }

    private static List<Map<String, Object>> settings(
            final List<String> values, final String source) {
        return values.stream().map(value -> setting(value, source)).toList();
    }

    private static Map<String, Object> setting(final String value, final String source) {
        return Map.of("value", value, "source", source);
    }
}
