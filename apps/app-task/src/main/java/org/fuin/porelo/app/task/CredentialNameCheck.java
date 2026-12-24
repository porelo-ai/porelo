package org.fuin.porelo.app.task;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Refuses a credential the run would point elsewhere, or names that become one variable, and
 * answers the credentials the start names. It makes nothing and adds no undo action.
 */
final class CredentialNameCheck implements LaunchStep<RepositorySettled, CredentialsNamed> {

    /** {@inheritDoc} */
    @Override
    public StepOutcome<CredentialsNamed> run(
            final RepositorySettled input, final StartNotices notices) {
        final org.fuin.porelo.core.project.Project project = input.project();
        final LaunchRequest request = input.request();
        // The run adds to what the project declares, and never takes one away or points it
        // elsewhere.
        final Map<String, String> declaredOrAdded = new LinkedHashMap<>(project.credentials());
        for (final Map.Entry<String, String> added : request.credentials().entrySet()) {
            final String declared = declaredOrAdded.get(added.getKey());
            if (declared != null && !declared.equals(added.getValue())) {
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.PROJECT_REFUSED,
                                java.util.List.of(
                                        "the project already names credential '"
                                                + added.getKey()
                                                + "' for '"
                                                + declared
                                                + "'; a run adds credentials and cannot point one of the project's elsewhere"),
                                false));
            }
            declaredOrAdded.put(added.getKey(), added.getValue());
        }
        // Here the project is the one this start reads, a repository's own settings merged in.
        final String names =
                StartCheck.namesRefused(
                        project.credentials().keySet(),
                        project.mcpServers().keySet(),
                        request.credentials().keySet());
        if (names != null) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.PROJECT_REFUSED,
                            java.util.List.of(names.substring(names.indexOf('\n') + 1)),
                            true));
        }
        return new StepOutcome.GoOn<>(new CredentialsNamed(declaredOrAdded));
    }
}
