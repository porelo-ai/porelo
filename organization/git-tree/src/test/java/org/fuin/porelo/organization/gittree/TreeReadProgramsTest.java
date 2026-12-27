package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.testing.OpeningRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for how many programs a read of the organization starts. */
class TreeReadProgramsTest {

    @TempDir Path dir;

    private GitTreeFixture organization;

    @BeforeEach
    void project() throws IOException {
        organization = new GitTreeFixture(dir);
        organization.found("mia");
        organization.fileCard("alice");
        organization.fileCard("bob");
        organization.makeProject("mia", "demo", "alice");
    }

    /** Changes the project's members until the history has this many commits. */
    private void historyOf(final int commits) throws IOException {
        for (int made = organization.commits(); made < commits; made++) {
            organization.addMember("alice", "demo", "bob", made % 2 == 0 ? "developer" : "admin");
        }
        assertThat(organization.commits()).as("the commits made").isEqualTo(commits);
    }

    /** The programs one read starts, going on from the record of this name when it is kept. */
    private List<List<String>> startedBy(final String record) throws IOException {
        final ProcessCommandRunner git = new ProcessCommandRunner();
        final List<List<String>> started = new ArrayList<>();
        final OrganizationQuestions read =
                organization.readWith(
                        new OpeningRunner(
                                git,
                                command -> {
                                    started.add(command.arguments());
                                    return git.run(command);
                                },
                                command -> started.add(command.arguments())),
                        record);
        assertThat(read.revision()).as("the read reached the tip").isEqualTo(organization.tip());
        assertThat(read.getRefusals()).as("and refused nothing").isEmpty();
        return started;
    }

    // Harm: a read takes longer with every change an organization ever made, up to many seconds.
    @Test
    void aLaterReadStartsAsManyProgramsForAHundredCommitsAsForEight() throws Exception {
        historyOf(8);
        startedBy("eight");
        final int eight = startedBy("eight").size();
        historyOf(100);
        startedBy("hundred");

        assertThat(startedBy("hundred")).as("the programs of a later read").hasSize(eight);
    }

    @Test
    void aCommitReadFirstCostsTheCheckOfItsSignatureAlone() throws Exception {
        historyOf(8);
        final int eight = startedBy("eight").size();
        historyOf(20);

        assertThat(startedBy("twenty")).as("the programs of a first read").hasSize(eight + 12);
    }

    // The trust record keeps no signer, so a later read checks again who signed each handover.
    @Test
    void aKeyHandedOnCostsEveryLaterReadOneCheckOfItsSignature() throws Exception {
        startedBy("record");
        final int before = startedBy("record").size();
        organization.handOn("alice", "alice-second");
        organization.handOn("alice", "alice-third");
        startedBy("record");

        assertThat(startedBy("record")).as("the programs of a later read").hasSize(before + 2);
    }
}
