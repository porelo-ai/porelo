package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationUnreachable.Cause;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A person shown only "could not be read" cannot tell a refused key from no network; and what the
 * forge says through git may quote the credential it was just lent, so it never reaches a display.
 */
class UnreachableCauseTest {

    private static final String LEAD = "cannot read the organization's repository";

    @Test
    void aRefusedKeyIsNamedWithGitsOwnWords() {
        final OrganizationUnreachable unreachable =
                GitFailures.fromGit(
                        LEAD,
                        "git@forge.example.org: Permission denied (publickey).\n"
                                + "fatal: Could not read from remote repository.\n");
        assertThat(unreachable.cause()).as("the refused key is named").isEqualTo(Cause.KEY_REFUSED);
        assertThat(unreachable.said())
                .as("git's own words are kept")
                .contains("Permission denied (publickey)");
        assertThat(unreachable.getMessage())
                .as("the message still carries the words a check reads")
                .startsWith(LEAD + ": ")
                .contains("Permission denied (publickey)");
    }

    @Test
    void gitsLinesReadAsSeparateClauses() {
        assertThat(
                        GitFailures.fromGit(
                                        LEAD,
                                        "error: unable to read askpass response from '/bin/false'\n"
                                                + "fatal: could not read Username\n")
                                .getMessage())
                .as("each of git's lines is its own clause, not run into the next")
                .endsWith("'/bin/false'; fatal: could not read Username");
    }

    @Test
    void anAddressCutAtTheEndKeepsNoneOfItsUserInformation() {
        final String said =
                GitFailures.fromGit(
                                LEAD,
                                "fatal: "
                                        + "x".repeat(370)
                                        + " 'https://alice:hunter2@forge.example/o.git'\n")
                        .getMessage();

        assertThat(said).doesNotContain("hunter2").doesNotContain("alice");
    }

    @Test
    void whatTheServerAnsweredIsNeverQuoted() {
        assertThat(
                        GitFailures.fromGit(
                                        LEAD,
                                        "fatal: invalid server response; got 'the-lent-token'\n")
                                .getMessage())
                .doesNotContain("the-lent-token");
    }

    @Test
    void anUntrustedHostKeyIsNamed() {
        assertThat(
                        GitFailures.fromGit(
                                        LEAD,
                                        "No ED25519 host key is known for forge.example.org.\n"
                                                + "Host key verification failed.\n")
                                .cause())
                .as("an untrusted host key is its own cause")
                .isEqualTo(Cause.HOST_KEY);
    }

    @Test
    void noNetworkIsNamed() {
        assertThat(
                        GitFailures.fromGit(
                                        LEAD,
                                        "ssh: Could not resolve hostname forge.example.org:"
                                                + " Temporary failure in name resolution\n")
                                .cause())
                .as("an unresolved name is no network")
                .isEqualTo(Cause.NO_NETWORK);
        assertThat(
                        GitFailures.fromGit(
                                        LEAD,
                                        "ssh: connect to host forge.example.org port 22:"
                                                + " Connection timed out\n")
                                .cause())
                .as("a connection that never came about is no network")
                .isEqualTo(Cause.NO_NETWORK);
    }

    // Harm: a person who may not read a project is told that the forge is down, or the other way.
    @ParameterizedTest(name = "{0}")
    @MethodSource("whatForgesSayOfADeniedRead")
    void aReadTheForgeDeniesIsNamed(final String forge, final String said) {
        final OrganizationUnreachable unreachable = GitFailures.fromGit(LEAD, said);

        assertThat(unreachable.cause().word()).as(forge).isEqualTo("not-allowed");
    }

    static Stream<Arguments> whatForgesSayOfADeniedRead() {
        final String over = "fatal: Could not read from remote repository.\n";
        return Stream.of(
                Arguments.of(
                        "a forge whose organization wants a single sign-on",
                        "ERROR: The 'acme' organization has enabled or enforced SAML SSO.\n"
                                + over),
                Arguments.of(
                        "the forge that names both reasons over ssh",
                        "remote: ERROR: You are not allowed to download code from this project.\n"
                                + over),
                Arguments.of(
                        "the forge that names user and key over ssh",
                        "User: 5:bob with Key: 7:laptop is not authorized to read"
                                + " acme/demo.\n"
                                + over),
                Arguments.of(
                        "the forge that says access denied over ssh",
                        "repository access denied.\n" + over),
                Arguments.of(
                        "any forge over https",
                        "fatal: unable to access 'https://forge.example.org/acme/demo.git/': The"
                                + " requested URL returned error: 403\n"));
    }

    // Harm: a forge that hides what is forbidden would be quoted as saying that nothing is there.
    @ParameterizedTest(name = "{0}")
    @MethodSource("whatForgesSayOfARepositoryTheyDoNotFind")
    void aRepositoryTheForgeDoesNotFindIsNamedAsNoMoreThanThat(
            final String forge, final String said) {
        final OrganizationUnreachable unreachable = GitFailures.fromGit(LEAD, said);

        assertThat(unreachable.cause().word()).as(forge).isEqualTo("missing-or-not-allowed");
        assertThat(unreachable.getMessage())
                .as("what the server says through git is matched and never passed on")
                .doesNotContain("remote:");
    }

    static Stream<Arguments> whatForgesSayOfARepositoryTheyDoNotFind() {
        final String over = "fatal: Could not read from remote repository.\n";
        final String https =
                "fatal: repository 'https://forge.example.org/acme/demo.git/' not found\n";
        return Stream.of(
                Arguments.of(
                        "the forge that hides which, in few words, over ssh",
                        "ERROR: Repository not found.\n" + over),
                Arguments.of(
                        "the forge that hides which, in few words, over https",
                        "remote: Repository not found.\n" + https),
                Arguments.of(
                        "the forge that names both reasons over ssh",
                        "remote: \nremote: ERROR: The project you were looking for could not be"
                                + " found or you don't have permission to view it.\nremote: \n"
                                + over),
                Arguments.of(
                        "the forge that names both reasons over https",
                        "remote: The project you were looking for could not be found or you don't"
                                + " have permission to view it.\n"
                                + https),
                Arguments.of(
                        "the forge that names user and key over ssh",
                        "Cannot find repository: acme/demo\n" + over),
                Arguments.of(
                        "the forge that names user and key over https",
                        "remote: Not found.\n" + https),
                Arguments.of(
                        "the forge that says no longer exists",
                        "remote: You may not have access to this repository or it no longer exists"
                                + " in this workspace. If you think this repository exists and you"
                                + " have access, make sure you are authenticated.\n"
                                + over),
                Arguments.of(
                        "the forge that says either, over ssh",
                        "The requested repository either does not exist or you do not have access."
                                + " If you believe this repository exists and you have access, make"
                                + " sure you're authenticated.\n"
                                + over),
                Arguments.of(
                        "the forge run by its own company, over https",
                        "fatal: remote error: Repository does not exist\nThe requested repository"
                                + " does not exist, or you do not have permission to access it.\n"),
                Arguments.of(
                        "the forge run by its own company, in two sentences, over ssh",
                        "Repository not found\nThe requested repository does not exist, or you do"
                                + " not have permission to access it.\n"
                                + over));
    }

    @Test
    void whatTheForgeSaidNeverReachesTheWords() {
        final OrganizationUnreachable unreachable =
                GitFailures.fromGit(
                        LEAD,
                        "remote: token ghx_secret_value is not valid\n"
                                + "fatal: Authentication failed for"
                                + " 'https://forge.example.org/acme/organization.git/'\n"
                                // Nothing after the server's error line is git's.
                                + "fatal: remote error: ghx_secret_value\n"
                                + "fatal: and a later line\n");
        assertThat(unreachable.said())
                .as("a line the forge wrote is left out")
                .doesNotContain("ghx_secret_value")
                .doesNotContain("a later line")
                .contains("Authentication failed");
        assertThat(unreachable.getMessage())
                .as("nor is it in the message")
                .doesNotContain("ghx_secret_value");
        assertThat(unreachable.cause())
                .as("a failed authentication is a refused key")
                .isEqualTo(Cause.KEY_REFUSED);
    }

    @Test
    void nothingGitSaidLeavesTheLeadAlone() {
        final OrganizationUnreachable unreachable =
                GitFailures.fromGit(LEAD, "remote: only the forge\n");
        assertThat(unreachable.said()).as("no words of git's").isNull();
        assertThat(unreachable.getMessage()).as("the lead alone").isEqualTo(LEAD);
        assertThat(unreachable.cause()).as("no cause to tell").isEqualTo(Cause.UNREACHABLE);
    }

    @Test
    void longWordsAreCut() {
        final String said = GitFailures.fromGit(LEAD, "fatal: " + "x".repeat(2000)).said();
        assertThat(said).as("a display is not flooded").isNotNull();
        assertThat(said.length()).as("cut").isLessThanOrEqualTo(400);
    }

    @Test
    void aGitThatDidNotStartIsNamedWithoutItsFolderAndInBounds() throws Exception {
        final Path folder = Files.createTempDirectory("scratch");
        final Command command = Command.of("no-such-git").in(folder);

        final CommandException failed =
                catchThrowableOfType(
                        CommandException.class, () -> new ProcessCommandRunner().run(command));

        assertThat(GitFailures.ofRun(failed).getMessage())
                .as("why, and no folder of this machine")
                .contains("no-such-git")
                .doesNotContain(folder.toString());
        assertThat(
                        GitFailures.ofRun(
                                        new CommandException(
                                                command, new IOException("x".repeat(9000)), ""))
                                .getMessage())
                .as("a display is not flooded")
                .hasSizeLessThan(500);
        Files.delete(folder);
    }
}
