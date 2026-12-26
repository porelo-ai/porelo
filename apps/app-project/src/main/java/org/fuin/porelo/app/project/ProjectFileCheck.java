package org.fuin.porelo.app.project;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.messaging.TransportSettingsCheck;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * Checks a draft {@code project.yml} against this machine, before a person commits it.
 *
 * <p><strong>Three answers, because they block different things</strong> (decided on 2026-09-30):
 * what Porelo refuses anywhere - YAML that does not parse, a key or value the schema refuses -
 * blocks the commit, a key this Porelo does not know among it; what this machine's {@code follow}
 * would refuse - an egress set it does not have - means this machine would not take it; and what
 * only this machine lacks - a destination, a vault entry, a transport - warns: one project may run
 * on machines set up differently.
 *
 * <p>A transport's section under {@code mail.transports} that declares settings blocks the commit,
 * as a start refuses it; an empty one is asked of the transport, when it offers a {@code settings}
 * check: what it would refuse anywhere blocks the commit, and what it warns of warns.
 */
public final class ProjectFileCheck {

    /** What a project of the reserved name is told. */
    private static final String RESERVED =
            "'"
                    + DefaultProject.NAME
                    + "' is the project every machine has for work on a repository no other project"
                    + " names; no other project may be called that. Name it differently.";

    /**
     * What a draft is, on this machine.
     *
     * @param refused What Porelo refuses anywhere; blocks the commit.
     * @param refusedHere What this machine's follow would refuse.
     * @param warnings What only this machine lacks, or does not know.
     */
    public record Result(List<String> refused, List<String> refusedHere, List<String> warnings) {}

    private ProjectFileCheck() {}

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settings(Object section) {
        return section instanceof Map<?, ?> said ? (Map<String, Object>) said : Map.of();
    }

    /**
     * Checks a draft.
     *
     * @param context This machine.
     * @param text The draft's text.
     * @return What it is here.
     */
    public static Result check(PoreloContext context, String text) {
        final List<String> refused = new ArrayList<>();
        final List<String> refusedHere = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final Project project;
        try {
            project =
                    ProjectReader.withoutCredentials(
                            ProjectReader.read(new StringReader(text), "project.yml"),
                            "project.yml");
        } catch (ProjectException ex) {
            refused.add(String.valueOf(ex.getMessage()));
            return new Result(refused, refusedHere, warnings);
        }
        if (DefaultProject.is(project.name())) {
            // Refused anywhere: every machine has a project of that name already.
            refused.add(RESERVED);
        }
        for (final org.fuin.porelo.core.project.Repository repository : project.allRepositories()) {
            try {
                context.paths().egress().egressSets().origins(project.egress().sets());
            } catch (org.fuin.porelo.shield.EgressSetException ex) {
                refusedHere.add("an egress set this machine does not have: " + ex.getMessage());
            }
        }
        final Destination.Found destinations = Destination.found(context.paths().xdg().data());
        final var providers = context.declaredProviders();
        // A provider this machine does not know: a start here refuses it, so no task falls back.
        final String unknownProvider = ModelChoice.unknownProvider(project, providers);
        if (unknownProvider != null) {
            refusedHere.add(unknownProvider);
        }
        final String misplaced =
                destinations.misplaced(project.credentials(), project.mcpServers(), providers);
        if (misplaced != null) {
            refusedHere.add(misplaced.substring(misplaced.indexOf('\n') + 1));
        }
        final Map<String, org.fuin.porelo.vault.VaultEntry> stored =
                context.readableCredentials().orElse(null);
        project.mcpServers()
                .forEach(
                        (entry, name) -> {
                            final Destination destination =
                                    destinations.resolve(name, providers, null);
                            if (destination == null) {
                                final String refusal = destinations.refusal(name, providers);
                                warnings.add(
                                        "MCP server '"
                                                + entry
                                                + "' is for '"
                                                + name
                                                + "', and "
                                                + (refusal != null
                                                        ? refusal
                                                        : "no destination of that name is declared"
                                                                + " on this machine"));
                            } else if (destination.mcp()
                                    && destination.takesKey()
                                    && stored != null
                                    && !stored.containsKey(entry)) {
                                warnings.add(
                                        "MCP server '"
                                                + entry
                                                + "' takes a key, which is not in this machine's"
                                                + " vault");
                            }
                        });
        project.credentials()
                .forEach(
                        (entry, destination) -> {
                            if (destinations.resolve(destination, providers, null) == null) {
                                final String refusal = destinations.refusal(destination, providers);
                                warnings.add(
                                        "credential '"
                                                + entry
                                                + "' is for '"
                                                + destination
                                                + "', and "
                                                + (refusal != null
                                                        ? refusal
                                                        : "no destination or provider of that name"
                                                                + " is declared on this machine"));
                            }
                            if (stored != null && !stored.containsKey(entry)) {
                                warnings.add(
                                        "credential '"
                                                + entry
                                                + "' is not in this machine's vault");
                            }
                        });
        for (final String scheme : project.mail().conversations()) {
            if (TransportDirectory.of(context.paths().messaging()).find(scheme) == null) {
                warnings.add(
                        "no '"
                                + scheme
                                + "' transport is installed on this machine, so its tasks cannot message");
            }
        }
        // A section that declares settings is refused, as a start refuses it; an empty one is the
        // transport's to judge, which otherwise refuses it only when setup runs, at the first task
        // start - after the commit.
        final TransportLifecycle transports =
                new TransportLifecycle(context, TransportDirectory.of(context.paths().messaging()));
        project.mail()
                .transports()
                .forEach(
                        (scheme, section) -> {
                            final String where = "mail.transports." + scheme + ": ";
                            final String declared = ProjectMembers.declared(project, scheme);
                            if (declared != null) {
                                // A start refuses it: the check says so in the same words.
                                refused.add(declared);
                                return;
                            }
                            try {
                                final TransportSettingsCheck.SettingsCheck said =
                                        transports.settings(scheme, settings(section));
                                if (said != null) {
                                    said.refused().forEach(each -> refused.add(where + each));
                                    said.warnings().forEach(each -> warnings.add(where + each));
                                }
                            } catch (TransportLifecycle.Refused ex) {
                                warnings.add(where + "not checked: " + ex.getMessage());
                            }
                        });
        return new Result(refused, refusedHere, warnings);
    }
}
