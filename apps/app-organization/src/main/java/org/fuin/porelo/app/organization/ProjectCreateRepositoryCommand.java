package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.ReviewAdapter;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Creates a project's Git repository: on the forge, with its first signed commit and its address
 * filed. A run stopped anywhere is answered again under the same {@code --id}, each step finding
 * its own work.
 */
@Command(
        name = "create-repository",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Creates the project's Git repository, signs its first project.yml, and files its"
                        + " address.")
public class ProjectCreateRepositoryCommand extends OrgWriting {

    /** Makes the repository; replaced by a test, which has no forge. */
    @FunctionalInterface
    interface Maker {
        void make(AccountContext machine, OrganizationForge organization, String name);
    }

    @Parameters(paramLabel = "PROJECT", description = "The project.")
    private String project = "";

    Maker maker = ProjectCreateRepositoryCommand::made;

    private @Nullable String address;

    private @Nullable String note;

    @Option(
            names = "--review",
            description = "Whether a merge needs another person: required or optional.")
    private @Nullable String review;

    @Override
    OrganizationWrites.Written write(
            final AccountContext machine,
            final Session opened,
            final OrganizationWrites.Change change)
            throws IOException {
        final Created created =
                create(
                        machine,
                        opener,
                        opened,
                        change,
                        project,
                        review,
                        maker,
                        UnaryOperator.identity());
        address = created.address();
        note = created.note();
        return created.written();
    }

    @Override
    @Nullable String repositoriesOf() {
        return project;
    }

    /**
     * What creating a repository made.
     *
     * @param written The filing of its address.
     * @param address Its address.
     * @param note What required review waits for, or {@code null}.
     */
    record Created(OrganizationWrites.Written written, String address, @Nullable String note) {}

    /**
     * Creates a project's repository, reading the organization anew: who may, and where it stands.
     *
     * @param machine The machine.
     * @param opener Opens the organization.
     * @param opened Who acts.
     * @param change Under which id; without a base, against what is read here.
     * @param project The project.
     * @param review What its first file says of a review, or {@code null}.
     * @param maker Makes the repository on the forge.
     * @return What it made.
     * @param said What a refusal says once the person may go on, for a caller with more to say.
     * @throws IOException When something unexpected happened; the change may have been made.
     */
    static Created create(
            final AccountContext machine,
            final OrgAccess.Opener opener,
            final Session opened,
            final OrganizationWrites.Change change,
            final String project,
            final @Nullable String review,
            final Maker maker,
            final UnaryOperator<Refused> said)
            throws IOException {
        final OrgAccess.Reading reading = OrgAccess.read(machine, opener);
        if (reading.stale()) {
            throw said.apply(
                    new Refused(
                            Refused.CANNOT_SAY,
                            "the organization cannot be reached to say who may",
                            null));
        }
        final OrganizationQuestions state = reading.answers();
        final Optional<String> filed = state.getProjectRepository(project);
        // The id is looked for first: what it filed stands, whoever may do what by now.
        if (filed.isPresent()) {
            final Optional<OrganizationWrites.Written> before =
                    opened.writes().addressFiled(change, project);
            if (before.isPresent()) {
                // A receipt applies none of the retry's options and judges no current file.
                return new Created(before.orElseThrow(), filed.orElseThrow(), null);
            }
        }
        ProjectRepositoryCommand.admin(state, project, change.acting().login());
        try {
            return making(machine, opened, change, project, review, maker, state);
        } catch (Refused refused) {
            throw said.apply(refused);
        }
    }

    private static Created making(
            final AccountContext machine,
            final Session opened,
            final OrganizationWrites.Change change,
            final String project,
            final @Nullable String review,
            final Maker maker,
            final OrganizationQuestions state)
            throws IOException {
        // Asked again, the address is filed and the id answers; otherwise nothing is made on a
        // state the person did not see, which a new id could then only call taken.
        if (change.base() != null
                && !change.base().equals(state.revision())
                && state.getProjectRepository(project).isEmpty()) {
            throw new Refused(
                    Refused.MOVED_ON,
                    "the organization has moved on: ask again with the revision this answers as"
                            + " --base, and the same --id",
                    state.revision());
        }
        final OrganizationForge central = OrgAccess.required(machine);
        final String organization = central.repository();
        final String at =
                state.getProjectRepository(project).orElseGet(() -> beside(organization, project));
        final @Nullable String chosen =
                review == null ? null : ProjectRepositoryCommand.review(review);
        final String first = firstFile(project, chosen);
        if (state.getProjectRepository(project).isEmpty()) {
            // The change's own check of the organization, which may wait for a token: nothing is
            // made or pushed for a filing it would refuse.
            opened.writes().addressFiled(change, project);
        }
        try {
            try {
                opened.files().found(change, OrgAccess.reached(organization, at), first);
            } catch (Refused refused) {
                if (Refused.NO_REPOSITORY.equals(refused.reason())) {
                    maker.make(machine, central, project);
                    opened.files().found(change, OrgAccess.reached(organization, at), first);
                } else {
                    throw refused;
                }
            }
        } catch (OrganizationUnreachable ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the project's repository did not take its first commit, or cannot be reached:"
                            + " ask again with the same --id",
                    null);
        }
        final OrganizationWrites.Change filing =
                change.base() == null
                        ? new OrganizationWrites.Change(
                                change.acting(), state.revision(), change.id())
                        : change;
        return new Created(
                opened.writes().changeProjectRepository(filing, project, at),
                at,
                note(state, project, chosen == null ? Repository.REVIEW_OPTIONAL : chosen));
    }

    @Override
    void more(final Map<String, @Nullable Object> answer) {
        answer.put("address", address);
        if (note != null) {
            answer.put("note", note);
        }
    }

    private static @Nullable String note(
            final OrganizationQuestions state,
            final String project,
            final @Nullable String review) {
        if (!Repository.REVIEW_REQUIRED.equals(review)
                || ProjectRepositoryCommand.hasSecondAdmin(
                        state.getProjectMembers(project).orElse(List.of()))) {
            return null;
        }
        return "With required review, a merge waits for a second admin's approval. To change it, run 'porelo project review "
                + project
                + " optional' for the entry to edit in project.yml, then commit it signed with a project admin's key.";
    }

    /** A project starts with nothing but what its file must say; its admin fills it from there. */
    static String firstFile(final String project) {
        return firstFile(project, null);
    }

    /** As {@link #firstFile(String)}, saying whether a merge needs another person's approval. */
    static String firstFile(final String project, final @Nullable String review) {
        return org.fuin.porelo.core.project.file.ProjectFileWriter.write(
                new org.fuin.porelo.core.project.file.ProjectFile(
                        new org.fuin.porelo.core.project.file.ProjectInfo(
                                project, "", "guarded", null, review, null),
                        new org.fuin.porelo.core.project.file.Image(
                                "ubuntu:24.04", Map.of(), null, null),
                        null,
                        null,
                        null,
                        null,
                        null,
                        Map.of(),
                        null,
                        Map.of(),
                        Map.of()));
    }

    /** A project's repository stands beside the organization's, reached the same way. */
    static String beside(final String organization, final String project) {
        final String trimmed = organization.replaceAll("/+$", "");
        final String ending = trimmed.endsWith(".git") ? ".git" : "";
        return trimmed.substring(0, trimmed.lastIndexOf('/') + 1) + project + ending;
    }

    static void made(
            final AccountContext machine, final OrganizationForge organization, final String name) {
        final ForgeAddress origin = organization.address();
        final OrganizationAccess.@Nullable ForgeReach reach;
        try {
            reach = OrganizationAccess.adminReach(machine, organization);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    organization.adapter() != null
                            ? String.valueOf(ex.getMessage())
                            : "no single forge adapter answers for "
                                    + OrganizationForge.instance(origin)
                                    + ": install the forge's adapter, then ask again with the"
                                    + " same --id",
                    null);
        }
        if (reach == null) {
            if (machine.readableCredentials().isEmpty()) {
                throw new Refused(
                        Refused.VAULT_SHUT,
                        "the vault is shut, and the token to make the repository may be in it",
                        null);
            }
            if (!machine.hasVault()) {
                throw OrgAccess.withoutVault();
            }
            throw new Refused(Refused.CANNOT_SAY, OrganizationAccess.adminMissing(origin), null);
        }
        new ForgeRepositoryMaker(
                        reach.adapter(), () -> ReviewAdapter.admin(machine, reach.adapter()))
                .make(origin.forge(), reach.access(), origin.organization(), name);
    }
}
