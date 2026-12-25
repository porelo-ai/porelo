package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The token files of a task's credential broker. Harm guarded: a token made anew or cut short is
 * worth nothing to the container, which holds the one it was made with.
 */
class BrokerTokensTest {

    @TempDir Path dir;

    private static TaskHelpers brokered() {
        return new TaskHelpers(
                List.of(
                        new TaskHelpers.Helper(
                                CredentialWiring.BROKER,
                                List.of(
                                        "porelo",
                                        "vault",
                                        "serve",
                                        "--credential",
                                        "an-account",
                                        "--route",
                                        "one=https://one.example/a=b",
                                        "--route",
                                        "two=https://two.example",
                                        "--port",
                                        "41234"),
                                Map.of(),
                                TaskHelpers.BEFORE)));
    }

    @Test
    void aBrokerNeedsItsOwnTokenAndOneForEachRoute() {
        assertThat(BrokerTokens.of(brokered(), dir))
                .extracting(BrokerTokens.Needed::credential, BrokerTokens.Needed::file)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "an-account", dir.resolve(TaskSecrets.PROVIDER_FILE)),
                        org.assertj.core.groups.Tuple.tuple(
                                "one",
                                dir.resolve(TaskSecrets.ROUTES_DIRECTORY).resolve("one.token")),
                        org.assertj.core.groups.Tuple.tuple(
                                "two",
                                dir.resolve(TaskSecrets.ROUTES_DIRECTORY).resolve("two.token")));
    }

    @Test
    void aTaskWithoutABrokerNeedsNone() {
        assertThat(BrokerTokens.of(new TaskHelpers(List.of()), dir)).isEmpty();
    }

    @Test
    void whatIsMissingIsWhatIsNotThereOrEmpty() throws Exception {
        final Path routes = Files.createDirectories(dir.resolve(TaskSecrets.ROUTES_DIRECTORY));
        Files.writeString(dir.resolve(TaskSecrets.PROVIDER_FILE), "a-token");
        Files.writeString(routes.resolve("one.token"), "\n");

        assertThat(BrokerTokens.missing(brokered(), dir))
                .extracting(BrokerTokens.Needed::credential)
                .containsExactly("one", "two");
    }

    @Test
    void eachTokenIsTheVaultsOfItsOwnCredential() {
        final List<BrokerTokens.Needed> needed = BrokerTokens.of(brokered(), dir);
        final TaskSecrets.Tokens kept =
                new TaskSecrets.Tokens(null, "account", Map.of("one", "first"));

        assertThat(needed.get(0).kept(kept)).isEqualTo("account");
        assertThat(needed.get(1).kept(kept)).isEqualTo("first");
        assertThat(needed.get(2).kept(kept)).as("never kept").isNull();
    }

    @Test
    void aTokenIsWrittenOwnerOnlyInAFolderOfTheOwnersAndNothingStaysBesideIt() throws Exception {
        final Path file = dir.resolve(TaskSecrets.ROUTES_DIRECTORY).resolve("one.token");

        BrokerTokens.write(file, "marker");

        assertThat(file).hasContent("marker");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                .isEqualTo("rw-------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())))
                .isEqualTo("rwx------");
        try (Stream<Path> left = Files.list(file.getParent())) {
            assertThat(left).containsExactly(file);
        }
    }

    @Test
    void whatIsSaidOfATokenNamesItsCredentialAndFileAndNeverTheToken() throws Exception {
        final BrokerTokens.Needed needed = BrokerTokens.of(brokered(), dir).getFirst();
        BrokerTokens.write(needed.file(), "marker");

        assertThat(needed.said())
                .contains("'an-account'", needed.file().toString())
                .doesNotContain("marker");
    }

    private static TaskHelpers withRepositories() {
        return new TaskHelpers(
                List.of(
                        new TaskHelpers.Helper(
                                CredentialWiring.REPOSITORY_BROKER,
                                List.of("porelo", "vault", "repositories", "--port", "41235"),
                                Map.of(),
                                TaskHelpers.BEFORE)));
    }

    @Test
    void aRepositoryBrokerNeedsTheOneTokenOfItsAddresses() {
        final BrokerTokens.Needed needed = BrokerTokens.of(withRepositories(), dir).getFirst();

        assertThat(needed.file()).isEqualTo(dir.resolve(TaskSecrets.REPOSITORY_FILE));
        assertThat(needed.kept(new TaskSecrets.Tokens(null, "account", Map.of(), "addresses")))
                .isEqualTo("addresses");
        assertThat(needed.kept(new TaskSecrets.Tokens(null, "account", Map.of())))
                .as("never kept")
                .isNull();
        assertThat(needed.said())
                .contains("package repositories", needed.file().toString())
                .doesNotContain("''");
    }
}
