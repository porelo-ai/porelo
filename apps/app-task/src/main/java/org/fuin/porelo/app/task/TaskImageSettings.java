package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.common.RemovedSetting;
import org.fuin.porelo.contracts.daemon.taskcare.ImageSetting;
import org.fuin.porelo.contracts.daemon.taskcare.ImageSettingsAnswer;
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
     * @return The answer.
     */
    public static ImageSettingsAnswer read(final PoreloContext context, final String task) {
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

    private static ImageSettingsAnswer known(final ImageSettings settings, final String built) {
        return ImageSettingsAnswer.builder()
                .known(true)
                .baseImage(setting(settings.baseImage(), settings.baseImageSource()))
                .packages(sourced(settings.packages()))
                .tools(
                        settings.tools().stream()
                                .map(value -> setting(value, ImageRecording.PORELO))
                                .toList())
                .lines(sourced(settings.lines()))
                .agent(
                        setting(
                                settings.agent(),
                                settings.agent().isEmpty() ? "" : ImageRecording.AGENT_PACKAGE))
                .agentVersion(settings.agentVersion())
                .securityClass(setting(settings.securityClass(), settings.securityClassSource()))
                .recorded(built)
                // What a repository's own files in 'default' took out of the image, as recorded on
                // it.
                .removed(settings.removed().stream().map(TaskImageSettings::removed).toList())
                .build();
    }

    private static ImageSettingsAnswer unknown() {
        final ImageSetting none = setting("", "");
        return ImageSettingsAnswer.builder()
                .known(false)
                .baseImage(none)
                .packages(List.of())
                .tools(List.of())
                .lines(List.of())
                .agent(none)
                .agentVersion("")
                .securityClass(none)
                .recorded("")
                .removed(List.of())
                .build();
    }

    private static List<ImageSetting> sourced(final List<ImageSettings.Sourced> values) {
        return values.stream().map(each -> setting(each.value(), each.source())).toList();
    }

    private static ImageSetting setting(final String value, final String source) {
        return ImageSetting.builder().value(value).source(source).build();
    }

    private static RemovedSetting removed(final ImageSettings.Sourced removed) {
        return RemovedSetting.builder().key(removed.value()).by(removed.source()).build();
    }
}
