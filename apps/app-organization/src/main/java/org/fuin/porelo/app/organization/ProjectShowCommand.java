package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable.Cause;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Answers one project, for the organization's people, or one of this machine alone. */
@Command(
        name = "show",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Answers a project of the organization, for its people, or of this machine.")
public class ProjectShowCommand extends OrgReading {

    /** Says what each transport of a project is lent, or {@code null} where there are none. */
    private final @Nullable Function<Project, Map<String, Map<String, String>>> transports;

    /** This machine's copy, or {@code null} for a program that judges by none. */
    private final @Nullable ProjectCopy copy;

    /** Constructor for a program without transports: its answer leaves their part out. */
    public ProjectShowCommand() {
        this(null, null);
    }

    /**
     * Constructor.
     *
     * @param transports Says what each transport of a project is lent, or {@code null} for a
     *     program without transports.
     * @param copy This machine's copy, taken anew once a newer file was read, or {@code null}.
     */
    public ProjectShowCommand(
            final @Nullable Function<Project, Map<String, Map<String, String>>> transports,
            final @Nullable ProjectCopy copy) {
        this.transports = transports;
        this.copy = copy;
    }

    @Option(
            names = "--refresh",
            description =
                    "Waits for fresh organization and project checks and answers their replacement value.")
    private boolean refresh;

    /** Reads a project's own file; replaced by a test, which has no forge to read it from. */
    @FunctionalInterface
    interface Files {
        ProjectFiles.Read read(
                AccountContext machine, String address, List<OrganizationQuestions.SigningKey> keys)
                throws IOException;
    }

    /** Reads it at its forge, with this person's own access and nobody else's. */
    static final Files FORGE =
            (machine, address, keys) ->
                    OrganizationKeeping.found()
                            .projectFiles(
                                    machine.runner(),
                                    OrganizationAccess.lent(machine),
                                    CommitSigning.agent(""),
                                    OrgAccess.projectFiles(machine))
                            .read(address, keys);

    Files files = FORGE;

    @Parameters(index = "0", paramLabel = "PROJECT", description = "The project.")
    private String project = "";

    @Override
    Map<String, @Nullable Object> answer(final AccountContext machine) throws IOException {
        // Every machine has it and no organization holds it, so none is asked.
        if (DefaultProject.is(project)) {
            return local(new DefaultProject(machine).file().toString(), machine);
        }
        final String localFile = OrgAccess.localProjects(machine).get(project);
        if (OrgAccess.repository(machine).isEmpty() && localFile != null) {
            return local(localFile, machine);
        }
        try (ProjectShowSource early =
                refresh && files == FORGE
                        ? ProjectShowSource.start(machine, opener, project)
                        : null) {
            final OrgAccess.Reading reading = display(machine, refresh);
            final OrganizationQuestions state = reading.answers();
            final Optional<OrganizationQuestions.Project> held =
                    state.getProjects().stream()
                            .filter(each -> each.project().equals(project))
                            .findFirst();
            if (held.isPresent()) {
                return filed(
                        machine,
                        reading,
                        held.orElseThrow(),
                        OrgAccess.ownLogin(machine).orElse(null),
                        early);
            }
            if (localFile != null) {
                return local(localFile, machine);
            }
            throw new Refused(Refused.NOT_FOUND, "no such project", state.revision());
        }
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
            final AccountContext machine,
            final OrgAccess.Reading reading,
            final OrganizationQuestions.Project held,
            final @Nullable String login,
            final @Nullable ProjectShowSource early)
            throws IOException {
        final OrganizationQuestions state = reading.answers();
        final List<OrganizationQuestions.Member> members =
                state.getProjectMembers(project).orElse(List.of());
        final OrganizationQuestions.Member me =
                members.stream()
                        .filter(member -> member.login().equals(login))
                        .findFirst()
                        .orElse(null);
        // The roles say who may change a project; who may read it is the forge's to say.
        if (!ofTheOrganization(state, login, me != null)) {
            throw new Refused(
                    Refused.NOT_ALLOWED,
                    "the organization's people see this, and this computer holds no card that"
                            + " stands in it",
                    state.revision());
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("project", project);
        answer.put("revision", state.revision());
        answer.put("stale", reading.stale());
        reading.age(answer);
        answer.put("first_admin", held.firstAdmin());
        answer.put("host", held.host());
        answer.put("opened", held.filed());
        answer.put("address", state.getProjectRepository(project).orElse(null));
        answer.put("me", me == null ? null : Map.of("role", me.role(), "locked", me.locked()));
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
            putLent(answer, null);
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
            unread.put("cause", ProjectNumbers.NOT_READ_YET);
            putLent(answer, null);
            final OrganizationProjects.Placed placed =
                    copy == null ? null : OrganizationProjects.of(machine).find(project);
            if (placed != null) {
                sayStillJudges(placed);
            }
            return answer;
        }
        final List<OrganizationQuestions.SigningKey> keys = state.signingKeys(project);
        final String address = state.getProjectRepository(project).orElseThrow();
        final ProjectFiles.Read prepared =
                early == null ? null : early.read(machine, state, login, keys);
        final Instant began = prepared == null || early == null ? Instant.now() : early.began();
        final ProjectFiles.Read read =
                prepared == null
                        ? files.read(machine, OrgAccess.reached(machine, address), keys)
                        : prepared;
        keep(machine, ProjectNumbers.Outcome.of(address, began, read));
        takeHere(machine, read);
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
        if (ProjectFiles.CANNOT_SAY.equals(read.state())) {
            final Cause cause = ProjectNumbers.causeOf(read);
            repositories.put("cause", cause.word());
            repositories.put("why", meaning(cause.word()));
        } else if (read.why() != null) {
            repositories.put("why", read.why());
        }
        answer.put("repositories", repositories);
        // What is lent to a project is its members' to know.
        putLent(answer, me == null ? null : file);
        return answer;
    }

    /**
     * Whether a login is a person of the organization whose card is not revoked. A card refused is
     * no card, but a member's standing is the project's to say.
     */
    private static boolean ofTheOrganization(
            final OrganizationQuestions state, final @Nullable String login, final boolean member) {
        return state.getPersons().stream()
                .filter(person -> person.login().equals(login))
                .anyMatch(
                        person ->
                                !person.revoked()
                                        && (member
                                                || !Organization.REFUSED.equals(person.state())));
    }

    private void sayStillJudges(final OrganizationProjects.Placed placed) {
        saying("Porelo still judges " + project + " by revision " + placed.revision());
    }

    /** What is shown is what this machine judges by; where it cannot be, the person is told. */
    private void takeHere(final AccountContext machine, final ProjectFiles.Read read)
            throws IOException {
        if (copy == null) {
            return;
        }
        final OrganizationProjects.Placed placed = OrganizationProjects.of(machine).find(project);
        if (placed == null || placed.revision().equals(read.revision())) {
            return;
        }
        if (!ProjectFiles.READ.equals(read.state())) {
            sayStillJudges(placed);
            return;
        }
        final String why = copy.take(project);
        if (why != null) {
            saying("the file shown is not taken on this machine: " + why);
            return;
        }
        final OrganizationProjects.Placed now = OrganizationProjects.of(machine).find(project);
        if (now != null && !now.revision().equals(read.revision())) {
            saying(
                    "the file changed again meanwhile: Porelo judges "
                            + project
                            + " by revision "
                            + now.revision()
                            + ", not by the one shown");
        }
    }

    /** Keeps the number for the organization's display, which this answer does not wait on. */
    private void keep(final AccountContext machine, final ProjectNumbers.Outcome outcome) {
        try {
            ProjectNumbers.of(machine).keep(Map.of(project, outcome));
        } catch (IOException ex) {
            saying("the number of the project's repositories was not kept: " + ex.getMessage());
        }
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

    private Map<String, @Nullable Object> local(final String file, final AccountContext machine) {
        final Project read;
        try {
            read =
                    ReadTimings.measure(
                            ReadTimings.Phase.READ,
                            () -> machine.projectReader().read(Path.of(file)));
            ReadTimings.result(ReadTimings.Result.LOCAL);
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
        putLent(answer, read);
        return answer;
    }

    /** Adds what the project's transports are lent, nothing while its file is not read. */
    private void putLent(final Map<String, @Nullable Object> answer, final @Nullable Project read) {
        if (transports != null) {
            answer.put("lent", read == null ? Map.of() : transports.apply(read));
        }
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
        repositories.put("cause", null);
        return repositories;
    }
}
