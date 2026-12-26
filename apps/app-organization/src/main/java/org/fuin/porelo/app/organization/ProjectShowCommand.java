package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.OrganizationAccess;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Answers one project, for its members, or one registered on this machine alone. */
@Command(
        name = "show",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Answers a project of the organization, for its members, or of this machine.")
public class ProjectShowCommand extends OrgReading {

    @Option(
            names = "--refresh",
            description =
                    "Waits for fresh organization and project checks and answers their replacement value.")
    private boolean refresh;

    /** Reads a project's own file; replaced by a test, which has no forge to read it from. */
    @FunctionalInterface
    interface Files {
        ProjectFiles.Read read(
                PoreloContext machine, String address, List<OrganizationQuestions.SigningKey> keys)
                throws IOException;
    }

    Files files =
            (machine, address, keys) ->
                    OrganizationKeeping.found()
                            .projectFiles(
                                    machine.runner(),
                                    OrganizationAccess.lent(machine),
                                    CommitSigning.agent(""),
                                    OrgAccess.projectFiles(machine))
                            .read(address, keys);

    @Parameters(index = "0", paramLabel = "PROJECT", description = "The project.")
    private String project = "";

    @Override
    Map<String, @Nullable Object> answer(final PoreloContext machine) throws IOException {
        // Every machine has it and no organization holds it, so none is asked.
        if (DefaultProject.is(project)) {
            return local(new DefaultProject(machine).file().toString(), machine);
        }
        final String localFile = OrgAccess.localProjects(machine).get(project);
        if (OrgAccess.repository(machine).isEmpty() && localFile != null) {
            return local(localFile, machine);
        }
        final OrgAccess.Reading reading = display(machine, refresh);
        final OrganizationQuestions state = reading.answers();
        final Optional<OrganizationQuestions.Project> held =
                state.getProjects().stream()
                        .filter(each -> each.project().equals(project))
                        .findFirst();
        if (held.isPresent()) {
            return filed(
                    machine, reading, held.orElseThrow(), OrgAccess.ownLogin(machine).orElse(null));
        }
        if (localFile != null) {
            return local(localFile, machine);
        }
        throw new Refused(Refused.NOT_FOUND, "no such project", state.revision());
    }

    @Override
    void text(final Map<String, @Nullable Object> answer) {
        line("Project: " + answer.get("project"));
        line("Revision: " + answer.get("revision"));
        line("Host: " + answer.get("host"));
        staleness(answer);
        if (answer.get("repositories") instanceof Map<?, ?> repositories) {
            final Object why = repositories.get("why");
            line("Repositories: " + repositories.get("state") + (why == null ? "" : ": " + why));
            reviewWaits(String.valueOf(answer.get("project")), repositories);
        }
    }

    /** One line for every setting no merge can meet, so it never reads as a merge waiting. */
    private void reviewWaits(final String project, final Map<?, ?> repositories) {
        final boolean own = repositories.get("review_waits") instanceof String;
        final List<String> waiting = new ArrayList<>();
        int rows = 0;
        if (repositories.get("names") instanceof List<?> names) {
            for (final Object name : names) {
                if (name instanceof Map<?, ?> row) {
                    rows++;
                    if (row.get("review_waits") instanceof String) {
                        waiting.add(String.valueOf(row.get("name")));
                    }
                }
            }
        }
        if (own && waiting.size() == rows) {
            line(
                    "Review: required for the project and all its repositories, but the project has no"
                            + " second admin, so no merge can be approved; "
                            + change(project, true));
        } else if (own || !waiting.isEmpty()) {
            if (own) {
                waiting.addFirst("the project's own repository");
            }
            line(
                    "Review: required for "
                            + String.join(", ", waiting)
                            + ", but the project has no second admin, so no merge there can be"
                            + " approved; "
                            + change(project, own));
        }
    }

    /** The project's own setting also covers every repository that names none of its own. */
    private static String change(final String project, final boolean own) {
        final String named = "'porelo project review " + project + " NAME optional'";
        return own
                ? "run 'porelo project review "
                        + project
                        + " optional' to change it, or "
                        + named
                        + " for a repository naming its own"
                : "run " + named + " to change it";
    }

    private static void reviewWait(final Map<String, @Nullable Object> row) {
        if (Repository.REVIEW_REQUIRED.equals(row.get("review"))) {
            row.put("review_waits", "no second admin");
        }
    }

    private Map<String, @Nullable Object> filed(
            final PoreloContext machine,
            final OrgAccess.Reading reading,
            final OrganizationQuestions.Project held,
            final @Nullable String login)
            throws IOException {
        final OrganizationQuestions state = reading.answers();
        final List<OrganizationQuestions.Member> members =
                state.getProjectMembers(project).orElse(List.of());
        final OrganizationQuestions.Member me =
                members.stream()
                        .filter(member -> member.login().equals(login))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new Refused(
                                                Refused.NOT_ALLOWED,
                                                "a project member sees this; porelo org shows the"
                                                        + " organization's other people the rest",
                                                state.revision()));
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("project", project);
        answer.put("revision", state.revision());
        answer.put("stale", reading.stale());
        reading.age(answer);
        answer.put("first_admin", held.firstAdmin());
        answer.put("host", held.host());
        answer.put("opened", held.filed());
        answer.put("address", state.getProjectRepository(project).orElse(null));
        answer.put("me", Map.of("role", me.role(), "locked", me.locked()));
        answer.put(
                "members",
                members.stream()
                        .map(
                                member ->
                                        Map.of(
                                                "login",
                                                member.login(),
                                                "role",
                                                member.role(),
                                                "locked",
                                                member.locked()))
                        .toList());
        if (!held.filed()) {
            answer.put("repositories", repositories("not-opened", project, List.of()));
            answer.put("lent", Map.of());
            return answer;
        }
        // Keys read earlier may be of someone removed since: they judge nothing fresh.
        if (reading.stale()) {
            final Map<String, @Nullable Object> unread =
                    repositories("cannot-say", project, List.of());
            unread.put(
                    "why",
                    "the organization's state is the last one kept here ("
                            + (answer.get("stale_why") instanceof Map<?, ?> why
                                    ? because(why)
                                    : "kept")
                            + "); 'porelo project show "
                            + project
                            + " --refresh' reads the repositories");
            answer.put("repositories", unread);
            answer.put("lent", Map.of());
            return answer;
        }
        final List<OrganizationQuestions.SigningKey> keys = state.signingKeys(project);
        final ProjectFiles.Read read =
                files.read(
                        machine,
                        OrgAccess.reached(
                                machine, state.getProjectRepository(project).orElseThrow()),
                        keys);
        final Project file = read.project();
        final List<Map<String, @Nullable Object>> names = file == null ? List.of() : names(file);
        final Map<String, @Nullable Object> repositories =
                repositories(
                        read.state(), file == null ? project : file.ownRepository().name(), names);
        repositories.put("review", file == null ? null : file.review());
        if (!ProjectRepositoryCommand.hasSecondAdmin(members)) {
            reviewWait(repositories);
            names.forEach(ProjectShowCommand::reviewWait);
        }
        repositories.put("revision", read.revision());
        repositories.put("file_signer", signer(read, keys));
        if (read.why() != null) {
            repositories.put("why", read.why());
        }
        answer.put("repositories", repositories);
        answer.put("lent", file == null ? Map.of() : lent(file, machine));
        return answer;
    }

    /** The admin whose signature makes the file read: without them it stands refused. */
    private static @Nullable String signer(
            final ProjectFiles.Read read, final List<OrganizationQuestions.SigningKey> keys) {
        if (!ProjectFiles.READ.equals(read.state())) {
            return null;
        }
        return keys.stream()
                .filter(key -> key.key().equals(read.signer()))
                .map(OrganizationQuestions.SigningKey::login)
                .findFirst()
                .orElse(null);
    }

    private Map<String, @Nullable Object> local(final String file, final PoreloContext machine) {
        final Project read;
        try {
            read = machine.projectReader().read(Path.of(file));
        } catch (RuntimeException ex) {
            // What the reader says quotes the file, and the file is this person's own.
            throw new Refused(
                    Refused.CANNOT_SAY, "this machine's project file does not read", null);
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("project", project);
        answer.put("revision", null);
        answer.put("stale", false);
        answer.put("checked_at", null);
        answer.put("age_seconds", null);
        answer.put("first_admin", null);
        answer.put("host", null);
        answer.put("opened", null);
        answer.put("address", null);
        answer.put("me", null);
        answer.put("members", List.of());
        // 'default' has no own repository: its file is written from the repositories added here.
        final Map<String, @Nullable Object> repositories =
                repositories(
                        "read",
                        DefaultProject.is(project) ? null : read.ownRepository().name(),
                        names(read));
        repositories.put("review", read.review());
        answer.put("repositories", repositories);
        answer.put("lent", lent(read, machine));
        return answer;
    }

    /**
     * Names, for each transport the project gives settings, the instances a credential is lent at,
     * as the installed transport says when asked its settings. A transport that is not installed,
     * offers no settings or names none lends nothing and is left out. Public for the tests that use
     * it, which live in another package.
     *
     * @param read The project file.
     * @param context The machine.
     * @return Transport name to what it is lent, each by the name its describe gives, as the
     *     credential's instance {@code <transport>@<instance>}; sorted.
     */
    public static Map<String, Map<String, String>> lent(
            final Project read, final org.fuin.porelo.app.base.PoreloContext context) {
        final Map<String, Map<String, String>> shown = new java.util.TreeMap<>();
        final org.fuin.porelo.app.messaging.TransportLifecycle lifecycle =
                new org.fuin.porelo.app.messaging.TransportLifecycle(
                        context, TransportDirectory.of(context.paths().messaging()));
        for (final Map.Entry<String, Object> each : read.mail().transports().entrySet()) {
            final Map<String, Object> settings = new LinkedHashMap<>();
            if (each.getValue() instanceof Map<?, ?> declared) {
                declared.forEach((key, value) -> settings.put(String.valueOf(key), value));
            }
            try {
                final var said = lifecycle.settings(each.getKey(), settings);
                if (said != null && !said.lent().isEmpty()) {
                    final Map<String, String> instances = new java.util.TreeMap<>();
                    said.lent()
                            .forEach(
                                    (name, address) ->
                                            instances.put(name, each.getKey() + "@" + address));
                    shown.put(each.getKey(), instances);
                }
            } catch (final org.fuin.porelo.app.messaging.TransportLifecycle.Refused ex) {
                // Said where the settings are checked; here only what is lent is shown.
            }
        }
        return shown;
    }

    /** A project of one repository names it as its own upstream, with no list of them. */
    private List<Map<String, @Nullable Object>> names(final Project read) {
        if (read.repositories().isEmpty() && read.upstream() != null) {
            // No row, so nothing a person could give a central to.
            return List.of(name(project, shown(read.upstream()), read.review(), null));
        }
        return read.repositories().stream()
                .map(
                        repository ->
                                name(
                                        repository.name(),
                                        shown(repository.upstream()),
                                        repository.review(),
                                        Objects.requireNonNullElse(
                                                shown(repository.central()), "")))
                .toList();
    }

    /** An address without a credential; none where a password cannot be told apart in it. */
    private static @Nullable String shown(final @Nullable String address) {
        return address == null ? null : AddressCredential.without(address);
    }

    private static Map<String, @Nullable Object> name(
            final String name,
            final @Nullable String upstream,
            final String review,
            final @Nullable String central) {
        final Map<String, @Nullable Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("upstream", upstream);
        row.put("review", review);
        if (central != null) {
            row.put("central", central);
        }
        return row;
    }

    /**
     * The repositories' part of an answer.
     *
     * @param state Whether the file was read.
     * @param own The project's own repository, named like the project, or {@code null} for a
     *     project that has none.
     * @param names The repositories its file names.
     * @return The part, in the order a program reads it.
     */
    private static Map<String, @Nullable Object> repositories(
            final String state,
            final @Nullable String own,
            final List<Map<String, @Nullable Object>> names) {
        final Map<String, @Nullable Object> repositories = new LinkedHashMap<>();
        repositories.put("state", state);
        repositories.put("revision", null);
        repositories.put("own", own);
        repositories.put("names", names);
        return repositories;
    }
}
