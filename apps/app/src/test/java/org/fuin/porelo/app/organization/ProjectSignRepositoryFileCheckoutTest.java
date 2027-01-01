package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.gittree.ProjectFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;

/**
 * Signing a repository's file from the checkouts a person keeps. Harm guarded: the signature goes
 * only to the repository the judged project file names for the checkout, and only for a signer the
 * organization names, with no project taken on this machine.
 */
class ProjectSignRepositoryFileCheckoutTest {

    private static final String TEXT = "egress:\n  domains:\n    - repo.example.org\n";

    private static final String PROJECT_ADDRESS = "https://forge.example.org/acme/demo.git";

    @TempDir private Path dir;

    private RegistryCheckout machine;

    private Path forge;

    private Path web;

    private Path project;

    private String acting = "alice";

    @BeforeEach
    void checkoutsOfTheOrganizationsProjectAndOfItsRepository() throws Exception {
        machine = new RegistryCheckout(dir);
        forge = dir.resolve("web.git");
        git(dir, "init", "-q", "--bare", "-b", "main", forge.toString());
        web = dir.resolve("web");
        git(dir, "clone", "-q", forge.toString(), web.toString());
        git(web, "checkout", "-q", "-b", "main");
        Files.writeString(web.resolve("porelo.yml"), TEXT);
        git(web, "add", "porelo.yml");
        git(web, "commit", "-q", "-m", "Unsigned settings");
        git(web, "push", "-q", "origin", "main");

        project = dir.resolve("demo");
        git(dir, "init", "-q", "-b", "main", project.toString());
        Files.writeString(
                project.resolve("project.yml"),
                "project:\n  name: demo\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\nrepositories:\n  web:\n    upstream: \""
                        + forge
                        + "\"\n");
        git(project, "add", "project.yml");
        git(
                project,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + machine.keyFiles.get("alice"),
                "commit",
                "-q",
                "-S",
                "-m",
                "The project");

        new OrgCheckouts(dir.resolve("organization"), Map.of("demo", project))
                .write(machine.context());
    }

    @AfterEach
    void close() {
        machine.close();
    }

    @Test
    void aDeveloperSignsTheCheckoutTheyRunInWithNoProjectTaken() throws Exception {
        final String read = main(web);

        assertThat(run("-C", web.toString(), "--yes", "--base", read, "--id", "sign-web", "--json"))
                .as("signed: %s", machine.err)
                .isZero();

        assertThat(main(forge)).as("the forge holds a new commit").isNotEqualTo(read);
        assertThat(git(forge, "show", "--no-patch", "--format=%B", main(forge)))
                .contains("Porelo-Signs-Anew: porelo.yml");
        assertThat(main(web)).as("so does the checkout").isEqualTo(main(forge));
        final Map<?, ?> answer = machine.answer();
        assertThat(List.of(answer.get("project"), answer.get("repository"), answer.get("revision")))
                .as("the answer names what the checkout is of")
                .containsExactly("demo", "web", main(forge));
        assertThat(machine.paths.projects().organizationProjects())
                .as("no project was taken")
                .doesNotExist();
    }

    @Test
    void aLookShowsTheCheckoutsFileAndTheLineToSignIt() throws Exception {
        assertThat(run("-C", web.toString())).as("shown: %s", machine.err).isZero();

        assertThat(machine.out.toString())
                .contains("Repository: web")
                .contains("repo.example.org")
                .contains(
                        "Having read it: porelo project sign-repository-file -C "
                                + web
                                + " --yes --base "
                                + main(web));
        assertThat(main(web)).as("a look signs nothing").isEqualTo(main(forge));
    }

    @Test
    void aCheckoutOfNoRepositoryTheProjectsNameIsRefusedNamingBoth() throws Exception {
        final Path elsewhere = dir.resolve("elsewhere.git");
        git(dir, "clone", "-q", "--bare", forge.toString(), elsewhere.toString());
        git(web, "remote", "set-url", "origin", elsewhere.toString());
        final String read = main(forge);

        assertThat(run("-C", web.toString(), "--yes", "--base", read, "--json")).isEqualTo(66);

        assertThat(machine.answer().get("reason")).isEqualTo("not-found");
        assertThat(String.valueOf(machine.answer().get("words")))
                .contains(elsewhere.toString())
                .contains(forge.toString());
        assertThat(main(forge)).as("nothing is pushed").isEqualTo(read);
    }

    // Harm: the refusal of a checkout no project names prints the password in its origin.
    @ParameterizedTest
    @CsvSource({
        "https://me:marker-secret@forge.example/other.git, 66, https://forge.example/other.git",
        "https://me:pa/marker-secret@forge.example/other.git, 64, git remote set-url origin ADDRESS"
    })
    void aCheckoutsAddressIsSaidWithoutItsPassword(
            final String origin, final int code, final String said) throws Exception {
        git(web, "remote", "set-url", "origin", origin);

        assertThat(run("-C", web.toString(), "--yes", "--base", main(web), "--json"))
                .isEqualTo(code);

        assertThat(String.valueOf(machine.answer().get("words"))).contains(said);
        assertThat(machine.out.toString() + machine.err).doesNotContain("marker-secret");
    }

    // Harm: what came into the checkout since the person read it is signed unseen.
    @Test
    void aSigningWithoutTheRevisionReadOrWithAnOlderOneSignsNothing() throws Exception {
        final String read = main(web);
        Files.writeString(web.resolve("porelo.yml"), TEXT + "    - late.example.org\n");
        git(web, "commit", "-q", "-a", "-m", "Came in after the reading");
        git(web, "push", "-q", "origin", "main");
        final String moved = main(forge);

        assertThat(run("-C", web.toString(), "--yes", "--json")).as("no revision").isEqualTo(64);
        assertThat(String.valueOf(machine.answer().get("words"))).contains("--base");
        assertThat(run("-C", web.toString(), "--base", read, "--json"))
                .as("a look takes none")
                .isEqualTo(64);
        assertThat(run("-C", web.toString(), "--yes", "--base", read, "--json"))
                .as("main moved on")
                .isEqualTo(65);
        assertThat(machine.answer().get("reason")).isEqualTo("moved-on");

        assertThat(main(forge)).as("nothing is signed").isEqualTo(moved);
        assertThat(main(web)).isEqualTo(moved);
    }

    // Harm: a person signs a repository's file without seeing what came in since it was signed.
    @Test
    void aLookShowsWhatChangedSinceTheSignatureAndTheWholeFileWhenAskedFor() throws Exception {
        assertThat(run("-C", web.toString(), "--yes", "--base", main(web), "--json")).isZero();
        final String signed = main(web);
        Files.writeString(web.resolve("porelo.yml"), TEXT + "    - late.example.org\n");
        git(web, "commit", "-q", "-a", "-m", "One more");
        git(web, "push", "-q", "origin", "main");

        assertThat(run("-C", web.toString())).as("shown: %s", machine.err).isZero();
        assertThat(machine.out.toString())
                .contains("Compared with the last signed version, " + signed + ":")
                .contains("+      - late.example.org")
                .doesNotContain("The file, as signing would take it on:");

        assertThat(run("-C", web.toString(), "--full")).as("shown: %s", machine.err).isZero();
        assertThat(machine.out.toString())
                .contains("The file, as signing would take it on:\n" + TEXT)
                .contains("    - late.example.org");
    }

    @Test
    void aKeyOfNobodyInTheProjectSignsNothing() {
        acting = "bob";
        final String read = main(forge);

        assertThat(run("-C", web.toString(), "--yes", "--base", read, "--json")).isEqualTo(65);

        assertThat(machine.answer().get("reason")).isEqualTo("not-allowed");
        assertThat(main(forge)).isEqualTo(read);
    }

    private int run(final String... arguments) {
        machine.out.getBuffer().setLength(0);
        machine.err.getBuffer().setLength(0);
        final PoreloContext context = machine.context();
        final CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new PrintWriter(machine.out));
        line.setErr(new PrintWriter(machine.err));
        final CommandLine verb =
                line.getSubcommands().get("project").getSubcommands().get("sign-repository-file");
        if (verb.getCommand() instanceof ProjectSignRepositoryFileCommand command) {
            command.organization =
                    (ignored, checkout, projects) ->
                            Map.of(
                                    "demo",
                                    new ProjectSignRepositoryFileCommand.Signers(
                                            PROJECT_ADDRESS,
                                            List.of(
                                                    row("alice", "admin"),
                                                    row("hank", "developer"))));
            command.session =
                    ignored ->
                            new OrgWriting.Session(
                                    null,
                                    new OrganizationWrites.Acting(acting, machine.key(acting)),
                                    null,
                                    new ProjectFile(
                                            context.runner(),
                                            FetchAccess.NONE,
                                            new CommitSigning(
                                                    Map.of(),
                                                    Map.of(
                                                            machine.key(acting),
                                                            machine.keyFiles.get(acting))),
                                            dir.resolve("memory")));
        }
        final List<String> all = new ArrayList<>(List.of("project", "sign-repository-file"));
        all.addAll(List.of(arguments));
        return line.execute(all.toArray(String[]::new));
    }

    private SigningKey row(final String login, final String role) {
        return new SigningKey(
                login,
                role,
                machine.key(login),
                LocalDate.of(2000, 1, 1),
                LocalDate.of(2999, 1, 1),
                null);
    }

    private String main(final Path in) {
        return git(in, "rev-parse", "refs/heads/main");
    }

    private String git(final Path in, final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final Map<String, String> environment = new HashMap<>();
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_AUTHOR_NAME", "Person");
        environment.put("GIT_AUTHOR_EMAIL", "person@example.org");
        environment.put("GIT_COMMITTER_NAME", "Person");
        environment.put("GIT_COMMITTER_EMAIL", "person@example.org");
        return machine.runner
                .runOrFail(Command.of(command).in(in).withEnvironment(environment))
                .trimmedOutput();
    }
}
