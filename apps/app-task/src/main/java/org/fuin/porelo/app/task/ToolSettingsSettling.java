package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.project.Project;

/** Settles which credential reads each tool repository, and the tool settings placed. */
final class ToolSettingsSettling implements LaunchStep<RepositorySettled, ToolsSettled> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Settles which credential reads each of the project's tool repositories.
         *
         * @param project The project.
         * @return One row for each, in order.
         * @throws CredentialException When the credentials this machine records cannot be read.
         */
        List<PackagesNeed.Resolved> readBy(Project project);

        /**
         * Asks each adapter the project names for its tool's settings.
         *
         * @param project The project.
         * @param addresses The address each repository a credential reads is asked with, by name.
         * @return The files, or why the task must not start.
         */
        ToolSettings.Answer ask(Project project, Map<String, String> addresses);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    ToolSettingsSettling(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ToolsSettled> run(
            final RepositorySettled input, final StartNotices notices) {
        final Project project = input.project();
        // Asked before anything of the task is made: a build that cannot reach the repositories
        // the project declares would ask the tool's default hosts, which the egress refuses.
        // Which repositories a credential reads is settled once, by their addresses and paths. The
        // broker that serves them has no port and no token yet, so the adapter is asked with an
        // address of the same form, and once more when they are known.
        final List<PackagesNeed.Resolved> readBy;
        try {
            readBy = ports.readBy(project);
        } catch (CredentialException ex) {
            return refused(
                    "the credentials this machine records cannot be read, so the project's"
                            + " tool repositories cannot be matched to one: "
                            + ex.getMessage());
        }
        final ToolSettings.Answer answer =
                ports.ask(
                        project,
                        readBy.stream()
                                .filter(PackagesNeed.Resolved::brokered)
                                .map(each -> each.repository().name())
                                .collect(
                                        Collectors.toMap(
                                                name -> name,
                                                ToolSettings::standIn,
                                                (first, second) -> first)));
        return switch (answer) {
            case ToolSettings.Answer.Refused refused -> refused(refused.reason());
            case ToolSettings.Answer.Files files ->
                    new StepOutcome.GoOn<>(new ToolsSettled(readBy, files.files()));
        };
    }

    private static StepOutcome<ToolsSettled> refused(final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.TOOL_SETTINGS_REFUSED, List.of(line), true));
    }
}
