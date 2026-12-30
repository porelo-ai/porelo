package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SigningKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Signing a project's file on this machine. Harm guarded: a person signs the file, and Porelo goes
 * on refusing what it releases, by the file from before.
 */
class ProjectCopyTakenTest {

    private static final SigningKey KEY = SigningKey.generate("mia");

    @TempDir private Path dir;

    private final List<String> did = new ArrayList<>();

    private final StringWriter err = new StringWriter();

    private int sign(final @Nullable String notTaken, final boolean signs) {
        final ProjectSignCommand sign =
                new ProjectSignCommand(
                        project -> {
                            did.add("taken " + project);
                            return notTaken;
                        });
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        sign.setContext(
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0));
        final ProjectFiles files =
                (ProjectFiles)
                        Proxy.newProxyInstance(
                                ProjectFiles.class.getClassLoader(),
                                new Class<?>[] {ProjectFiles.class},
                                (proxy, method, arguments) -> {
                                    assertThat(method.getName()).isEqualTo("sign");
                                    if (!signs) {
                                        throw new Refused(Refused.MOVED_ON, "moved on", null);
                                    }
                                    did.add("signed");
                                    return new OrganizationWrites.Written(
                                            "c".repeat(40), "one", false);
                                });
        sign.session =
                machine ->
                        new OrgWriting.Session(
                                null,
                                new OrganizationWrites.Acting("mia", PersonCard.keyLine(KEY)),
                                KEY,
                                files);
        sign.places =
                (machine, project, login) ->
                        new ProjectRepositoryCommand.Place("/nowhere/" + project, List.of());
        final CommandLine line = new CommandLine(sign);
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err));
        return line.execute("demo", "--yes", "--base", "b".repeat(40), "--id", "one", "--json");
    }

    @Test
    void aSignedFileIsTakenOnThisMachineAtOnce() {
        assertThat(sign(null, true)).as("what it said: %s", err).isZero();

        assertThat(did).containsExactly("signed", "taken demo");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void aSignedFileThatIsNotTakenHereIsSaidAndStaysSigned() {
        assertThat(sign("cannot-say: why; Porelo still judges demo by revision c0", true)).isZero();

        assertThat(err.toString())
                .contains("signed")
                .contains("Porelo still judges demo by revision c0");
    }

    @Test
    void aFileThatWasNotSignedIsNotTaken() {
        assertThat(sign(null, false)).isEqualTo(65);

        assertThat(did).isEmpty();
    }
}
