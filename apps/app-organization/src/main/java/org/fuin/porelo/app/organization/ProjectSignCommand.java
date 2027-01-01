package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Signs a project's own file anew, for an admin who has read it. Without {@code --yes} it shows
 * what changed in it since it was last signed and why it stands refused, and changes nothing:
 * whoever signs takes on the whole of it, so {@code --yes} needs the revision they read.
 */
@Command(
        name = "sign",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Shows what changed in a project's own file since it was last signed, and with --yes"
                        + " signs it anew.")
public class ProjectSignCommand extends ProjectRepositoryCommand.Changing {

    /** Reads the file; replaced by a test, which has no forge to read it from. */
    @FunctionalInterface
    interface Looks {
        ProjectFiles.Look of(
                AccountContext machine, String address, ProjectRepositoryCommand.Place place)
                throws IOException;
    }

    /** This machine's copy, or {@code null} for a program that judges by none. */
    private final @Nullable ProjectCopy copy;

    /** Constructor for a program that keeps no copy of a project's file. */
    public ProjectSignCommand() {
        this(null);
    }

    /**
     * Constructor.
     *
     * @param copy This machine's copy, taken anew once the file is signed, or {@code null}.
     */
    public ProjectSignCommand(final @Nullable ProjectCopy copy) {
        this.copy = copy;
    }

    @Parameters(paramLabel = "PROJECT", description = "The project.")
    private String project = "";

    @Option(names = "--yes", description = "Signs it, as it stands at --base.")
    private boolean yes;

    @Option(names = "--full", description = "Shows the whole file, not only what changed in it.")
    private boolean full;

    /** What was read, for the lines a person gets. */
    private ProjectFiles.@Nullable Look seen;

    Looks looks =
            (machine, address, place) ->
                    OrganizationKeeping.found()
                            .projectFiles(
                                    machine.runner(),
                                    OrganizationAccess.lent(machine),
                                    CommitSigning.agent(""),
                                    OrgAccess.projectFiles(machine))
                            .look(address, place.keys(), project);

    @Override
    String project() {
        return project;
    }

    @Override
    Map<String, @Nullable Object> answer(final AccountContext machine) throws IOException {
        given.check(false, "a change of the organization itself");
        if (yes && base() == null) {
            throw new Refused(Refused.USAGE, "--yes needs --base, the revision you read", null);
        }
        if (!yes && (base() != null || id() != null)) {
            throw new Refused(Refused.USAGE, "--base and --id go with --yes", null);
        }
        if (!yes) {
            return look(machine);
        }
        final Map<String, @Nullable Object> answer = super.answer(machine);
        final String why = copy == null ? null : copy.take(project);
        if (why != null) {
            saying("the file is signed, but not taken on this machine: " + why);
        }
        return answer;
    }

    private Map<String, @Nullable Object> look(final AccountContext machine) throws IOException {
        final String login =
                OrgAccess.ownLogin(machine)
                        .orElseThrow(
                                () ->
                                        new Refused(
                                                Refused.NOT_ALLOWED,
                                                "a project admin may change this",
                                                null));
        final ProjectRepositoryCommand.Place place = places.of(machine, project, login);
        final ProjectFiles.Look look = looks.of(machine, place.address(), place);
        seen = look;
        final ProjectFiles.Read read = look.read();
        if (ProjectFiles.CANNOT_SAY.equals(read.state())) {
            throw new Refused(Refused.CANNOT_SAY, "the project repository cannot be reached", null);
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("project", project);
        answer.put("revision", look.revision());
        answer.put("of", of());
        answer.put("state", read.state());
        answer.put("why", read.why());
        answer.put("signer", read.signer());
        answer.put("file", look.text());
        SigningText.answer(answer, look);
        answer.put("blocked", look.blocked());
        return answer;
    }

    @Override
    OrganizationWrites.Written make(
            final ProjectFiles file,
            final OrganizationWrites.Change change,
            final ProjectRepositoryCommand.Place place)
            throws IOException {
        return file.sign(change, place.address(), place.keys(), project);
    }

    @Override
    @Nullable String repositoriesOf() {
        return project;
    }

    @Override
    void text(final Map<String, @Nullable Object> answer) {
        if (!answer.containsKey("state")) {
            super.text(answer);
            return;
        }
        line("Project: " + answer.get("project"));
        line("Revision: " + answer.get("revision"));
        final Object why = answer.get("why");
        line("State: " + answer.get("state") + (why == null ? "" : ": " + why));
        line("Signed by: " + answer.get("signer"));
        final ProjectFiles.Look look = seen;
        if (look != null) {
            SigningText.print(spec(), look, full);
        }
        final String signing =
                "porelo project sign "
                        + answer.get("project")
                        + " --yes --base "
                        + answer.get("revision");
        if (answer.get("blocked") != null) {
            line("A signature would not do: " + answer.get("blocked"));
        } else if (ProjectFiles.REFUSED.equals(answer.get("state"))) {
            line("Having read it: " + signing);
        } else {
            line("If another machine refuses it as older, having read it: " + signing);
        }
    }
}
